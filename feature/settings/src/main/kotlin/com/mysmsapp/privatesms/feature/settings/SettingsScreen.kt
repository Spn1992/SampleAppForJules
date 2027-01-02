@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.settings

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.NotificationsNone
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.common.ClipboardCopyResult
import com.mysmsapp.privatesms.core.common.SafeActivityLauncher
import com.mysmsapp.privatesms.core.common.SensitiveClipboardCopier
import com.mysmsapp.privatesms.core.common.runSuspendCatching
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.MultiNumberContactPickerDialog
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import com.mysmsapp.privatesms.core.designsystem.component.PickPhoneNumberContract
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.RestrictedSettingsUnlockChecklistContent
import com.mysmsapp.privatesms.core.designsystem.component.showAccessibleActionSnackbar
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.ConversationDoubleTapAction
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.FolderRetentionWindow
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortMode
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow
import com.mysmsapp.privatesms.core.model.PackageSourceKind
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SettingsAndRulesTransferGateway
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotOption
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import com.mysmsapp.privatesms.core.notifications.NotificationShadeMuteDuration
import com.mysmsapp.privatesms.core.notifications.NotificationShadeSnoozeDuration
import com.mysmsapp.privatesms.core.notifications.QuietHoursConfig
import com.mysmsapp.privatesms.core.security.AndroidXVaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultAuthOrchestrator
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.core.security.rememberBiometricAvailability
import com.mysmsapp.privatesms.core.security.rememberVaultAuthOrchestrator
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeAudienceScope
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreset
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeScheduleRule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Suppress("TooManyFunctions")
object SettingsTestTags {
    const val LOST_ROLE_BANNER = "lost_default_sms_banner"
    const val BANNER_RESTORE_BUTTON = "lost_default_sms_restore_button"
    const val SETTINGS_RESTORE_ROLE_BUTTON = "settings_restore_role_button"
    const val SETTINGS_OPEN_APP_INFO_BUTTON = "settings_open_app_info_button"
    const val SETTINGS_RETRY_ROLE_BUTTON = "settings_retry_role_button"
    const val SETTINGS_OPEN_BACKUP_BUTTON = "settings_open_backup_button"
    const val SETTINGS_EXPORT_SETTINGS_RULES_BUTTON = "settings_export_settings_rules_button"
    const val SETTINGS_IMPORT_SETTINGS_RULES_BUTTON = "settings_import_settings_rules_button"
    const val SETTINGS_IMPORT_PREVIEW_SHEET = "settings_import_preview_sheet"
    const val SETTINGS_IMPORT_PREVIEW_COUNTS = "settings_import_preview_counts"
    const val SETTINGS_IMPORT_PREVIEW_CONFIRM_BUTTON = "settings_import_preview_confirm_button"
    const val SETTINGS_IMPORT_PREVIEW_CANCEL_BUTTON = "settings_import_preview_cancel_button"
    const val SETTINGS_IMPORT_PREVIEW_APPLYING_STATUS = "settings_import_preview_applying_status"
    const val SETTINGS_IMPORT_PREVIEW_APPLY_ERROR = "settings_import_preview_apply_error"
    const val SETTINGS_TRANSFER_PROGRESS_INDICATOR = "settings_transfer_progress_indicator"
    const val SETTINGS_OPEN_APP_LOCK_BUTTON = "settings_open_app_lock_button"
    const val SETTINGS_OPEN_APP_ICON_DISGUISE_BUTTON = "settings_open_app_icon_disguise_button"
    const val SETTINGS_SWIPE_GESTURES_CARD = "settings_swipe_gestures_card"
    const val SETTINGS_CONVERSATION_GESTURES_CARD = "settings_conversation_gestures_card"
    const val SETTINGS_DOUBLE_TAP_QUICK_REACT_NOTE = "settings_double_tap_quick_react_note"
    const val SETTINGS_APPEARANCE_CARD = "settings_appearance_card"
    const val SETTINGS_APPEARANCE_CHAT_PREVIEW = "settings_appearance_chat_preview"
    const val SETTINGS_APPEARANCE_PREVIEW_INCOMING_BUBBLE = "settings_appearance_preview_incoming_bubble"
    const val SETTINGS_APPEARANCE_PREVIEW_OUTGOING_BUBBLE = "settings_appearance_preview_outgoing_bubble"
    const val SETTINGS_APPEARANCE_PREVIEW_INCOMING_TEXT = "settings_appearance_preview_incoming_text"
    const val SETTINGS_APPEARANCE_PREVIEW_OUTGOING_TEXT = "settings_appearance_preview_outgoing_text"
    const val SETTINGS_APPEARANCE_PREVIEW_INCOMING_TIME = "settings_appearance_preview_incoming_time"
    const val SETTINGS_APPEARANCE_PREVIEW_OUTGOING_TIME = "settings_appearance_preview_outgoing_time"
    const val SETTINGS_DYNAMIC_COLOR_SWITCH = "settings_dynamic_color_switch"
    const val SETTINGS_NETWORK_ACCESS_SUMMARY = "settings_network_access_summary"
    const val SETTINGS_DEFAULT_TAB_CARD = "settings_default_tab_card"
    const val SETTINGS_NOTIFICATIONS_CARD = "settings_notifications_card"
    const val SETTINGS_NOTIFICATION_PREVIEW_PRIVACY_CARD = "settings_notification_preview_privacy_card"
    const val SETTINGS_NOTIFICATIONS_SYSTEM_BUTTON = "settings_notifications_system_button"
    const val SETTINGS_NOTIFICATIONS_ALL_CHANNELS_BUTTON = "settings_notifications_all_channels_button"
    const val SETTINGS_NOTIFICATION_ACTIONS_SECTION = "settings_notification_actions_section"
    const val SETTINGS_NOTIFICATION_ACTIONS_PREVIEW_CARD = "settings_notification_actions_preview_card"
    const val SETTINGS_NOTIFICATION_ACTIONS_PRIVACY_NOTICE = "settings_notification_actions_privacy_notice"
    const val SETTINGS_NOTIFICATION_ACTIONS_PICKER_SHEET = "settings_notification_actions_picker_sheet"
    const val SETTINGS_NOTIFICATION_ACTIONS_MUTE_DURATION_SECTION = "settings_notification_actions_mute_duration_section"
    const val SETTINGS_NOTIFICATION_ACTIONS_SNOOZE_DURATION_SECTION = "settings_notification_actions_snooze_duration_section"
    const val SETTINGS_NOTIFICATION_ACTIONS_RESET_BUTTON = "settings_notification_actions_reset_button"
    const val SETTINGS_CONTACTS_CARD = "settings_contacts_card"
    const val SETTINGS_CONTACTS_GRANT_BUTTON = "settings_contacts_grant_button"
    const val SETTINGS_CONTACTS_APP_INFO_BUTTON = "settings_contacts_app_info_button"
    const val SETTINGS_APP_VERSION_SUMMARY = "settings_app_version_summary"
    const val SETTINGS_CONTACTS_PERMISSION_SUMMARY = "settings_contacts_permission_summary"
    const val SETTINGS_COPY_DIAGNOSTICS_BUTTON = "settings_copy_diagnostics_button"
    const val SETTINGS_HELP_CARD = "settings_help_card"
    const val SETTINGS_HELP_TROUBLESHOOTING_BUTTON = "settings_help_troubleshooting_button"
    const val SETTINGS_HELP_SHARE_DIAGNOSTICS_BUTTON = "settings_help_share_diagnostics_button"
    const val SETTINGS_HELP_DIALOG = "settings_help_dialog"
    const val SETTINGS_AUTO_DELETE_CARD = "settings_auto_delete_card"
    const val SETTINGS_AUTO_DELETE_KEEP_UNREAD_SWITCH = "settings_auto_delete_keep_unread_switch"
    const val SETTINGS_AUTO_DELETE_RUN_NOW_BUTTON = "settings_auto_delete_run_now_button"
    const val SETTINGS_AUTO_DELETE_RUN_NOW_CONFIRM_DIALOG = "settings_auto_delete_run_now_confirm_dialog"
    const val SETTINGS_AUTO_DELETE_RUN_NOW_CONFIRM_BUTTON = "settings_auto_delete_run_now_confirm_button"
    const val SETTINGS_AUTO_DELETE_RUN_NOW_DISMISS_BUTTON = "settings_auto_delete_run_now_dismiss_button"
    const val SETTINGS_SMART_SORTING_CARD = "settings_smart_sorting_card"
    const val SETTINGS_SMART_SORTING_MANAGE_BUTTON = "settings_smart_sorting_manage_button"
    const val SETTINGS_SMART_SORTING_RESORT_BUTTON = "settings_smart_sorting_resort_button"
    const val SETTINGS_SMART_SORTING_CREATE_FOLDER_BUTTON = "settings_smart_sorting_create_folder_button"
    const val SETTINGS_DELETE_MOVE_RULE_CONFIRM_DIALOG = "settings_delete_move_rule_confirm_dialog"
    const val SETTINGS_DELETE_MOVE_RULE_CONFIRM_BUTTON = "settings_delete_move_rule_confirm_button"
    const val SETTINGS_DELETE_MOVE_RULE_DISMISS_BUTTON = "settings_delete_move_rule_dismiss_button"
    const val SETTINGS_DELETE_KEYWORD_RULE_CONFIRM_DIALOG = "settings_delete_keyword_rule_confirm_dialog"
    const val SETTINGS_DELETE_KEYWORD_RULE_CONFIRM_BUTTON = "settings_delete_keyword_rule_confirm_button"
    const val SETTINGS_DELETE_KEYWORD_RULE_DISMISS_BUTTON = "settings_delete_keyword_rule_dismiss_button"
    const val SETTINGS_DELETE_FOLDER_CONFIRM_DIALOG = "settings_delete_folder_confirm_dialog"
    const val SETTINGS_DELETE_FOLDER_CONFIRM_BUTTON = "settings_delete_folder_confirm_button"
    const val SETTINGS_DELETE_FOLDER_DISMISS_BUTTON = "settings_delete_folder_dismiss_button"
    const val SETTINGS_CREATE_FOLDER_INPUT = "settings_create_folder_input"
    const val SETTINGS_CREATE_FOLDER_CONFIRM_BUTTON = "settings_create_folder_confirm_button"
    const val SETTINGS_CREATE_FOLDER_CANCEL_BUTTON = "settings_create_folder_cancel_button"
    const val SETTINGS_CREATE_FOLDER_DISCARD_DIALOG = "settings_create_folder_discard_dialog"
    const val SETTINGS_CREATE_FOLDER_DISCARD_CONFIRM_BUTTON = "settings_create_folder_discard_confirm_button"
    const val SETTINGS_CREATE_FOLDER_DISCARD_KEEP_BUTTON = "settings_create_folder_discard_keep_button"
    const val SETTINGS_RENAME_FOLDER_INPUT = "settings_rename_folder_input"
    const val SETTINGS_RENAME_FOLDER_CONFIRM_BUTTON = "settings_rename_folder_confirm_button"
    const val SETTINGS_RENAME_FOLDER_CANCEL_BUTTON = "settings_rename_folder_cancel_button"
    const val SETTINGS_RENAME_FOLDER_DISCARD_DIALOG = "settings_rename_folder_discard_dialog"
    const val SETTINGS_RENAME_FOLDER_DISCARD_CONFIRM_BUTTON = "settings_rename_folder_discard_confirm_button"
    const val SETTINGS_RENAME_FOLDER_DISCARD_KEEP_BUTTON = "settings_rename_folder_discard_keep_button"
    const val SETTINGS_STATUS_ANNOUNCEMENT = "settings_status_announcement"
    const val SETTINGS_DELIVERY_REPORTS_CARD = "settings_delivery_reports_card"
    const val SETTINGS_DELIVERY_REPORTS_SWITCH = "settings_delivery_reports_switch"
    const val SETTINGS_SIMPLE_CHARACTERS_CARD = "settings_simple_characters_card"
    const val SETTINGS_SIMPLE_CHARACTERS_SWITCH = "settings_simple_characters_switch"
    const val SETTINGS_ENTER_KEY_SENDS_CARD = "settings_enter_key_sends_card"
    const val SETTINGS_ENTER_KEY_SENDS_SWITCH = "settings_enter_key_sends_switch"
    const val SETTINGS_NOTIFICATION_PREVIEW_PRIVACY_GROUP = "settings_notification_preview_privacy_group"

    fun notificationPreviewPrivacyModeOption(mode: NotificationPreviewPrivacyMode): String =
        "settings_notification_preview_privacy_${mode.name.lowercase()}"

    const val SETTINGS_PER_SIM_NOTIFICATION_CHANNELS_SWITCH = "settings_per_sim_notification_channels_switch"
    const val SETTINGS_QUIET_HOURS_SECTION = "settings_quiet_hours_section"
    const val SETTINGS_QUIET_HOURS_SWITCH = "settings_quiet_hours_switch"
    const val SETTINGS_QUIET_HOURS_SUMMARY = "settings_quiet_hours_summary"
    const val SETTINGS_QUIET_HOURS_START_BUTTON = "settings_quiet_hours_start_button"
    const val SETTINGS_QUIET_HOURS_END_BUTTON = "settings_quiet_hours_end_button"
    const val SETTINGS_QUIET_HOURS_TIME_EDITOR = "settings_quiet_hours_time_editor"
    const val SETTINGS_QUIET_HOURS_TIME_EDITOR_DONE = "settings_quiet_hours_time_editor_done"
    const val SETTINGS_QUIET_HOURS_ALLOW_OTP_SWITCH = "settings_quiet_hours_allow_otp_switch"
    const val SETTINGS_QUIET_HOURS_ALLOW_VIP_SWITCH = "settings_quiet_hours_allow_vip_switch"
    const val SETTINGS_ASK_SIM_EVERY_TIME_CARD = "settings_ask_sim_every_time_card"
    const val SETTINGS_ASK_SIM_EVERY_TIME_SWITCH = "settings_ask_sim_every_time_switch"
    const val SETTINGS_OPEN_SPAM_AND_BLOCKED_BUTTON = "settings_open_spam_and_blocked_button"
    const val SETTINGS_SEARCH_INPUT = "settings_search_input"
    const val SETTINGS_SEARCH_CLEAR_BUTTON = "settings_search_clear_button"
    const val SETTINGS_SEARCH_EMPTY_STATE = "settings_search_empty_state"
    const val SETTINGS_DEFAULT_SMS_ROLE_CARD = "settings_default_sms_role_card"
    const val SETTINGS_SECTION_APPEARANCE_INBOX = "settings_section_appearance_inbox"
    const val SETTINGS_SECTION_MESSAGING = "settings_section_messaging"
    const val SETTINGS_SECTION_NOTIFICATIONS = "settings_section_notifications"
    const val SETTINGS_SECTION_PRIVACY_SECURITY = "settings_section_privacy_security"
    const val SETTINGS_SECTION_BACKUP_STORAGE = "settings_section_backup_storage"
    const val SETTINGS_SECTION_ADVANCED = "settings_section_advanced"
    const val SETTINGS_SECTION_ABOUT_SUPPORT = "settings_section_about_support"
    const val SETTINGS_HUB_LIST = "settings_hub_list"
    const val SETTINGS_HUB_CARD_APPEARANCE_INBOX = "settings_hub_card_appearance_inbox"
    const val SETTINGS_HUB_CARD_MESSAGING = "settings_hub_card_messaging"
    const val SETTINGS_HUB_CARD_NOTIFICATIONS = "settings_hub_card_notifications"
    const val SETTINGS_HUB_CARD_PRIVACY_SECURITY = "settings_hub_card_privacy_security"
    const val SETTINGS_HUB_CARD_BACKUP_STORAGE = "settings_hub_card_backup_storage"
    const val SETTINGS_HUB_CARD_ADVANCED = "settings_hub_card_advanced"
    const val SETTINGS_HUB_CARD_ABOUT_SUPPORT = "settings_hub_card_about_support"
    const val SETTINGS_AUTO_DELETE_RECYCLE_BIN_LINK = "settings_auto_delete_recycle_bin_link"

    fun sectionGroupHeader(headerKey: String): String = "settings_group_$headerKey"

    const val SETTINGS_DRILLDOWN_SMS_SIGNATURES = "settings_drilldown_sms_signatures"
    const val SETTINGS_DRILLDOWN_QUICK_REPLIES = "settings_drilldown_quick_replies"
    const val SETTINGS_DRILLDOWN_AUTO_REPLY = "settings_drilldown_auto_reply"
    const val SETTINGS_DRILLDOWN_AUTO_DELETE = "settings_drilldown_auto_delete"
    const val SETTINGS_DRILLDOWN_SMART_SORTING = "settings_drilldown_smart_sorting"
    const val SETTINGS_DRILLDOWN_REPEAT_UNREAD_ALERTS = "settings_drilldown_repeat_unread_alerts"
    const val SETTINGS_DRILLDOWN_NOTIFICATION_ACTION_BUTTONS = "settings_drilldown_notification_action_buttons"
    const val SETTINGS_DRILLDOWN_QUIET_HOURS = "settings_drilldown_quiet_hours"
    const val SETTINGS_DRILLDOWN_PER_SIM_NOTIFICATION_CHANNELS = "settings_drilldown_per_sim_notification_channels"
    const val SETTINGS_DRILLDOWN_PROMO_OPT_OUTS = "settings_drilldown_promo_opt_outs"
    const val SETTINGS_SUBSCREEN_BACK_BUTTON = "settings_subscreen_back_button"

    fun searchResultItem(key: String): String = "settings_search_result_$key"

    fun leftSwipeOption(action: InboxSwipeAction): String = "settings_left_swipe_${action.name.lowercase()}"

    fun rightSwipeOption(action: InboxSwipeAction): String = "settings_right_swipe_${action.name.lowercase()}"

    fun leftSwipeUiOption(option: SwipeActionUiOption): String = "settings_left_swipe_${option.name.lowercase()}"

    fun doubleTapMessageActionOption(action: ConversationDoubleTapAction): String = "settings_double_tap_message_${action.name.lowercase()}"

    fun rightSwipeUiOption(option: SwipeActionUiOption): String = "settings_right_swipe_${option.name.lowercase()}"

    fun themeOption(preference: ThemePreference): String = "settings_theme_option_${preference.name.lowercase()}"

    fun chatFontSizeOption(option: ChatFontSizeOption): String = "settings_chat_font_size_${option.name.lowercase()}"

    fun defaultInboxTabOption(tab: InboxFilterTab): String = "settings_default_tab_${tab.name.lowercase()}"

    fun notificationChannelRow(channelId: String): String = "settings_notification_channel_$channelId"

    fun repeatUnreadIntervalOption(minutes: Int): String = "settings_repeat_unread_interval_$minutes"

    fun repeatUnreadMaxCountOption(count: Int): String = "settings_repeat_unread_max_count_$count"

    fun notificationActionSlotRow(slotIndex: Int): String = "settings_notification_action_slot_row_${slotIndex + 1}"

    fun notificationActionPreviewButton(
        slotIndex: Int,
        option: NotificationActionSlotOption,
    ): String = "settings_notification_action_preview_${slotIndex + 1}_${option.name.lowercase()}"

    fun notificationActionSlotOption(
        slotIndex: Int,
        option: NotificationActionSlotOption,
    ): String = "settings_notification_action_slot_${slotIndex + 1}_${option.name.lowercase()}"

    fun notificationActionSlotSwapIndicator(option: NotificationActionSlotOption): String =
        "settings_notification_action_swap_indicator_${option.name.lowercase()}"

    fun notificationShadeMuteDurationOption(duration: NotificationShadeMuteDuration): String =
        "settings_notification_shade_mute_duration_${duration.storageValue.lowercase()}"

    fun notificationShadeSnoozeDurationOption(duration: NotificationShadeSnoozeDuration): String =
        "settings_notification_shade_snooze_duration_${duration.storageValue.lowercase()}"

    fun otpRetentionOption(window: OtpRetentionWindow): String = "settings_otp_retention_${window.name.lowercase()}"

    fun folderRetentionOption(
        bucket: String,
        window: FolderRetentionWindow,
    ): String = "settings_${bucket}_retention_${window.name.lowercase()}"

    fun deleteMoveRuleButton(ruleId: String): String = "settings_delete_move_rule_$ruleId"

    fun renameFolderButton(folderId: String): String = "settings_rename_folder_$folderId"

    fun deleteFolderButton(folderId: String): String = "settings_delete_folder_$folderId"

    fun moveFolderUpButton(folderId: String): String = "settings_move_folder_up_$folderId"

    fun moveFolderDownButton(folderId: String): String = "settings_move_folder_down_$folderId"

    const val SETTINGS_CUSTOM_FOLDER_ICON_GROUP = "settings_custom_folder_icon_group"
    const val SETTINGS_CUSTOM_FOLDER_COLOR_GROUP = "settings_custom_folder_color_group"

    fun customFolderRow(folderId: String): String = "settings_custom_folder_row_$folderId"

    fun customFolderLabel(folderId: String): String = "settings_custom_folder_label_$folderId"

    fun folderIconOption(iconKey: String?): String = "settings_folder_icon_${iconKey ?: "none"}"

    fun folderAccentOption(accentColorKey: String?): String = "settings_folder_accent_${accentColorKey ?: "default"}"
}

/**
 * Prominent banner displayed in Inbox / Home whenever `RoleManager.ROLE_SMS` is lost after
 * onboarding (`Success metric 3`, `Requirement 7`, `SPEC.md` Section 4.1).
 */
@Composable
fun LostDefaultSmsBanner(
    appName: String,
    onRestoreClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AccessibleStatusBanner(
        title = stringResource(R.string.settings_lost_default_sms_title, appName),
        message = stringResource(R.string.settings_lost_default_sms_body),
        severity = AccessibleStatusBannerSeverity.Warning,
        leadingIcon = Icons.Filled.WarningAmber,
        iconTint = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.large,
        modifier = modifier.testTag(SettingsTestTags.LOST_ROLE_BANNER),
        actionsContent = {
            PrivateSmsPrimaryButton(
                onClick = onRestoreClick,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.BANNER_RESTORE_BUTTON),
                shape = CircleShape,
            ) {
                Text(
                    text = stringResource(R.string.settings_lost_default_sms_restore_cta),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        },
    )
}

@Composable
@Suppress("CyclomaticComplexMethod", "LongParameterList")
fun SettingsRoute(
    viewModel: SettingsViewModel,
    onBackClick: (() -> Unit)?,
    onOpenVaultAndRecycleBinClick: (() -> Unit)? = null,
    onOpenBackupClick: (() -> Unit)? = null,
    onOpenAppLockClick: (() -> Unit)? = null,
    onOpenAppIconDisguiseClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    onOpenSpamAndBlockedClick: (() -> Unit)? = null,
    onWholeAppFlagSecureChanged: ((Boolean) -> Unit)? = null,
    onIncognitoKeyboardChanged: ((Boolean) -> Unit)? = null,
    onOtpClipboardAutoClearSecondsChanged: ((Int) -> Unit)? = null,
    authSessionManager: VaultAuthSessionManager? = null,
    biometricAuthenticator: VaultBiometricAuthenticator = remember { AndroidXVaultBiometricAuthenticator() },
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val latestActivity by rememberUpdatedState(LocalActivity.current)
    val coroutineScope = rememberCoroutineScope()
    var pendingDiagnosticsExport by remember { mutableStateOf<String?>(null) }
    var showErasePinSheet by remember { mutableStateOf(false) }
    var erasePinError by remember { mutableStateOf<String?>(null) }
    var erasePinThrottleSeconds by remember { mutableLongStateOf(0L) }

    LaunchedEffect(showErasePinSheet, uiState.eraseAllPinThrottledUntilMillis, viewModel) {
        if (!showErasePinSheet) {
            erasePinThrottleSeconds = 0L
            return@LaunchedEffect
        }
        while (true) {
            val remainingMs = viewModel.remainingEraseAllPinThrottleMillis()
            erasePinThrottleSeconds = viewModel.remainingEraseAllPinThrottleSeconds()
            if (remainingMs <= 0L) break
            delay(VaultAuthOrchestrator.THROTTLE_POLL_INTERVAL_MILLIS)
        }
    }

    val authOrchestrator =
        if (authSessionManager != null) {
            rememberVaultAuthOrchestrator(
                authSessionManager = authSessionManager,
                biometricAuthenticator = biometricAuthenticator,
            )
        } else {
            null
        }
    val isVaultPinConfigured =
        if (authSessionManager != null) {
            authSessionManager.isPinConfigured.collectAsStateWithLifecycle().value
        } else {
            false
        }
    val isPinConfigured = isVaultPinConfigured || uiState.hasConfiguredPinForErasure
    val effectiveErasePinThrottleSeconds =
        maxOf(
            authOrchestrator?.remainingThrottleSeconds ?: 0L,
            erasePinThrottleSeconds,
        )
    val isBiometricAvailableForErase =
        if (authOrchestrator != null) {
            authOrchestrator.isCachedBiometricAvailable
        } else {
            rememberBiometricAvailability(
                biometricAuthenticator = biometricAuthenticator,
                allowDeviceCredentialFallback = true,
            ).value == VaultBiometricAvailability.AVAILABLE
        }
    val eraseBiometricTitle = stringResource(R.string.settings_erase_all_biometric_title)
    val eraseBiometricSubtitle = stringResource(R.string.settings_erase_all_biometric_subtitle)
    val eraseBiometricNegative =
        if (isPinConfigured) {
            stringResource(R.string.settings_erase_all_biometric_negative)
        } else {
            stringResource(R.string.settings_erase_all_biometric_cancel)
        }
    val eraseAuthUnavailableMessage = stringResource(R.string.settings_erase_all_auth_unavailable)
    val eraseAuthFailedMessage = stringResource(R.string.settings_erase_all_auth_failed)

    fun triggerEraseAllAuthentication() {
        val request =
            VaultBiometricPromptRequest(
                title = eraseBiometricTitle,
                subtitle = eraseBiometricSubtitle,
                negativeButtonText = eraseBiometricNegative,
                allowDeviceCredentialFallback = true,
            )
        val onActivityUnavailable = {
            if (isPinConfigured) {
                erasePinError = eraseAuthUnavailableMessage
                showErasePinSheet = true
            } else {
                viewModel.onEraseAllAuthenticationFailed(eraseAuthFailedMessage)
            }
        }
        val onResult: (VaultBiometricAuthResult) -> Unit = { result ->
            handleEraseAllBiometricResult(
                result = result,
                isPinConfigured = isPinConfigured,
                unavailableMessage = eraseAuthUnavailableMessage,
                failedMessage = eraseAuthFailedMessage,
                onOpenPinSheet = { error ->
                    erasePinError = error
                    showErasePinSheet = true
                },
                onAuthenticated = viewModel::onEraseAllAuthenticationSucceeded,
                onCancelled = viewModel::onEraseAllAuthenticationCancelled,
                onFailed = viewModel::onEraseAllAuthenticationFailed,
            )
        }
        val orchestrator = authOrchestrator
        if (orchestrator != null && authSessionManager != null && isBiometricAvailableForErase) {
            orchestrator.authenticateWithBiometrics(
                request = request,
                onActivityUnavailable = onActivityUnavailable,
                onResult = onResult,
            )
        } else if (isBiometricAvailableForErase) {
            val hostActivity = latestActivity
            if (hostActivity == null) {
                onActivityUnavailable()
            } else {
                biometricAuthenticator.authenticate(
                    activity = hostActivity,
                    request = request,
                    onResult = onResult,
                )
            }
        } else if (isPinConfigured) {
            erasePinError = null
            showErasePinSheet = true
        } else {
            viewModel.onEraseAllAuthenticationFailed(eraseAuthFailedMessage)
        }
    }

    val latestTriggerEraseAllAuthentication by rememberUpdatedState(
        newValue = { triggerEraseAllAuthentication() },
    )

    val diagnosticsExportLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("text/plain"),
        ) { uri ->
            val payload = pendingDiagnosticsExport
            pendingDiagnosticsExport = null
            if (uri != null && payload != null) {
                coroutineScope.launch {
                    val ok =
                        withContext(Dispatchers.IO) {
                            runSuspendCatching {
                                context.contentResolver.openOutputStream(uri)?.use { stream ->
                                    stream.write(payload.toByteArray(Charsets.UTF_8))
                                    stream.flush()
                                } != null
                            }.getOrDefault(false)
                        }
                    viewModel.onDiagnosticsFileExported(ok)
                }
            }
        }

    val exportSettingsRulesLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("application/json"),
        ) { uri ->
            if (uri != null) {
                viewModel.onExportSettingsAndRulesToStream {
                    context.contentResolver.openOutputStream(uri)
                }
            }
        }

    val importSettingsRulesLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri != null) {
                viewModel.onPrepareSettingsAndRulesImport {
                    context.contentResolver.openInputStream(uri)
                }
            }
        }

    val roleLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult(),
        ) {
            viewModel.onSmsRoleRequestResult()
        }

    var hasRequestedContactsPermissionOnce by rememberSaveable { mutableStateOf(false) }
    val latestIsContactsPermanentlyDenied by rememberUpdatedState(uiState.isContactsPermissionPermanentlyDenied)
    val contactsPermissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            val activity = latestActivity
            val permanentlyDenied =
                !granted &&
                    hasRequestedContactsPermissionOnce &&
                    activity != null &&
                    !ActivityCompat.shouldShowRequestPermissionRationale(
                        activity,
                        Manifest.permission.READ_CONTACTS,
                    )
            viewModel.onContactsPermissionResult(
                granted = granted,
                permanentlyDenied = permanentlyDenied,
            )
        }

    val pickAwayModeExclusionContactLauncher =
        rememberLauncherForActivityResult(
            contract = PickPhoneNumberContract(),
        ) { contactUri: Uri? ->
            viewModel.onPickedAwayModeExclusionContactUri(contactUri)
        }
    val launchAwayModeExclusionContactPicker: () -> Unit = {
        try {
            pickAwayModeExclusionContactLauncher.launch(null)
        } catch (_: ActivityNotFoundException) {
            viewModel.onAwayModeContactPickerUnavailable()
        }
    }

    LaunchedEffect(viewModel, context) {
        val resolvedVersionLabel = withContext(Dispatchers.IO) { resolveAppVersionLabel(context) }
        viewModel.onAppVersionResolved(resolvedVersionLabel)
    }

    LifecycleResumeEffect(viewModel) {
        viewModel.onForegroundResume()
        onPauseOrDispose {
            // Foreground refresh lifecycle is owned by viewModelScope.
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                SettingsEffect.LaunchSmsRoleRequest -> {
                    runCatching {
                        roleLauncher.launch(viewModel.buildRequestSmsRoleIntent())
                    }.onFailure {
                        viewModel.onSmsRoleRequestResult()
                    }
                }

                SettingsEffect.OpenAppInfoSettings -> {
                    val result =
                        SafeActivityLauncher.startActivity(
                            context = context,
                            primaryIntent = viewModel.buildAppInfoSettingsIntent(),
                        )
                    viewModel.onAppInfoSettingsLaunchResult(result)
                }

                SettingsEffect.OpenAppNotificationSettings -> {
                    val result =
                        SafeActivityLauncher.startActivity(
                            context = context,
                            primaryIntent =
                                SettingsNotificationIntentFactory.buildAppNotificationSettingsIntent(
                                    packageName = uiState.packageName,
                                ),
                            fallbackIntent = viewModel.buildAppInfoSettingsIntent(),
                        )
                    viewModel.onNotificationSettingsLaunchResult(result)
                }

                is SettingsEffect.OpenChannelNotificationSettings -> {
                    val result =
                        SafeActivityLauncher.startActivity(
                            context = context,
                            primaryIntent =
                                SettingsNotificationIntentFactory.buildChannelNotificationSettingsIntent(
                                    packageName = uiState.packageName,
                                    channelId = effect.channelId,
                                ),
                            fallbackIntent = viewModel.buildAppInfoSettingsIntent(),
                        )
                    viewModel.onNotificationSettingsLaunchResult(result)
                }

                SettingsEffect.RequestContactsPermission -> {
                    val activity = latestActivity
                    val shouldOpenAppInfo =
                        latestIsContactsPermanentlyDenied ||
                            (
                                hasRequestedContactsPermissionOnce &&
                                    activity != null &&
                                    !ActivityCompat.shouldShowRequestPermissionRationale(
                                        activity,
                                        Manifest.permission.READ_CONTACTS,
                                    )
                            )
                    if (shouldOpenAppInfo) {
                        viewModel.onOpenContactsAppInfoClicked()
                    } else {
                        hasRequestedContactsPermissionOnce = true
                        runCatching {
                            contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                        }.onFailure {
                            viewModel.onContactsPermissionResult(granted = false)
                        }
                    }
                }

                SettingsEffect.OpenContactsAppInfoSettings -> {
                    val result =
                        SafeActivityLauncher.startActivity(
                            context = context,
                            primaryIntent = viewModel.buildAppInfoSettingsIntent(),
                        )
                    viewModel.onContactsAppInfoSettingsLaunchResult(result)
                }

                is SettingsEffect.CopyDiagnosticsReport -> {
                    val result = copyDiagnosticsToClipboard(context = context, report = effect.report)
                    viewModel.onDiagnosticsCopied(result)
                }

                is SettingsEffect.ExportDiagnosticsReport -> {
                    pendingDiagnosticsExport = effect.report
                    runCatching {
                        diagnosticsExportLauncher.launch(effect.suggestedFileName)
                    }.onFailure {
                        pendingDiagnosticsExport = null
                        viewModel.onDiagnosticsFileExported(false)
                    }
                }

                SettingsEffect.RequestEraseAllAuthentication -> {
                    latestTriggerEraseAllAuthentication()
                }

                SettingsEffect.OpenBatteryOptimizationSettings -> {
                    val opened =
                        BatteryOptimizationIntentFactory.openBatteryOptimizationSettings(
                            context = context,
                            packageName = uiState.packageName,
                        )
                    if (!opened) {
                        viewModel.onBatteryOptimizationSettingsUnavailable()
                    }
                }

                SettingsEffect.OpenExactAlarmSettings -> {
                    val result =
                        SafeActivityLauncher.startActivity(
                            context = context,
                            primaryIntent = viewModel.buildRequestExactAlarmIntent(),
                            fallbackIntent = viewModel.buildAppInfoSettingsIntent(),
                        )
                    viewModel.onExactAlarmSettingsLaunchResult(result)
                }
            }
        }
    }

    val hideVaultEntryPoints =
        authSessionManager?.isHideVaultEntryPointsEnabled?.collectAsStateWithLifecycle()?.value ?: false
    val effectiveOnOpenVaultAndRecycleBinClick =
        if (hideVaultEntryPoints) null else onOpenVaultAndRecycleBinClick
    val smartSortingEditorActions =
        remember(viewModel) {
            SmartSortingEditorActions(
                onToggleExpanded = viewModel::onToggleSmartSortingExpanded,
                onOpenCreateFolder = viewModel::onOpenCreateCustomFolderDialog,
                onOpenEditFolder = viewModel::onOpenEditCustomFolderDialog,
                onUpdateCustomFolderDraft = viewModel::onUpdateCustomFolderDraft,
                onDismissCustomFolderDialog = viewModel::onDismissCustomFolderDialog,
                onClearCustomFolderError = viewModel::onClearCustomFolderEditorError,
                onOpenEditMoveRule = viewModel::onOpenEditMoveRule,
                onUpdateMoveRuleDraft = viewModel::onUpdateMoveRuleDraft,
                onDismissMoveRuleEditor = viewModel::onDismissMoveRuleEditor,
                onOpenCreateKeywordRule = viewModel::onOpenCreateKeywordRule,
                onOpenEditKeywordRule = viewModel::onOpenEditKeywordRule,
                onUpdateKeywordRuleDraft = viewModel::onUpdateKeywordRuleDraft,
                onDismissKeywordRuleEditor = viewModel::onDismissKeywordRuleEditor,
                onRequestDeleteMoveRule = viewModel::onRequestDeleteMoveRule,
                onDismissDeleteMoveRule = viewModel::onDismissDeleteMoveRule,
                onRequestDeleteKeywordRule = viewModel::onRequestDeleteKeywordRule,
                onDismissDeleteKeywordRule = viewModel::onDismissDeleteKeywordRule,
                onRequestDeleteFolder = viewModel::onRequestDeleteFolder,
                onDismissDeleteFolder = viewModel::onDismissDeleteFolder,
            )
        }
    val smsParserTesterActions =
        remember(viewModel) {
            SmsParserTesterActions(
                onOpen = viewModel::onOpenSmsParserTester,
                onDismiss = viewModel::onDismissSmsParserTester,
                onLoadRecentLocalSms = viewModel::onLoadSmsParserTesterData,
                onSelectRecentSms = viewModel::onSelectRecentSmsForParserTester,
                onSenderChange = viewModel::onSmsParserTesterSenderChanged,
                onBodyChange = viewModel::onSmsParserTesterBodyChanged,
                onRunDiagnosis = viewModel::onRunSmsParserTesterDiagnosis,
                onToggleAmountIndex = viewModel::onToggleSmsParserTesterAmountIndex,
                onOpenInlineRuleForm = viewModel::onOpenSmsParserTesterInlineRuleForm,
                onDebitKeywordsChange = viewModel::onSmsParserTesterDebitKeywordsChanged,
                onCreditKeywordsChange = viewModel::onSmsParserTesterCreditKeywordsChanged,
                onSaveCustomRule = viewModel::onSaveSmsParserTesterCustomRule,
            )
        }

    Box(modifier = Modifier.fillMaxSize()) {
        SettingsScreen(
            uiState = uiState,
            onBackClick = onBackClick,
            onRestoreDefaultSmsClick = viewModel::onRestoreDefaultSmsClicked,
            onOpenAppInfoClick = viewModel::onOpenAppInfoClicked,
            onRetryRolePromptClick = viewModel::onManualRetryRoleClicked,
            onToggleOemGuide = viewModel::onToggleOemGuide,
            onSelectOemSkin = viewModel::onSelectOemSkin,
            onSelectThemePreference = viewModel::onSelectThemePreference,
            onToggleDynamicColor = viewModel::onToggleDynamicColor,
            onOpenVaultAndRecycleBinClick = effectiveOnOpenVaultAndRecycleBinClick,
            hideVaultEntryPoints = hideVaultEntryPoints,
            onOpenBackupClick = onOpenBackupClick,
            onExportSettingsAndRulesClick = {
                try {
                    exportSettingsRulesLauncher.launch(SettingsAndRulesTransferGateway.DEFAULT_EXPORT_FILE_NAME)
                } catch (_: ActivityNotFoundException) {
                    viewModel.onSettingsAndRulesPickerUnavailable()
                }
            },
            onImportSettingsAndRulesClick = {
                try {
                    importSettingsRulesLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                } catch (_: ActivityNotFoundException) {
                    viewModel.onSettingsAndRulesPickerUnavailable()
                }
            },
            onConfirmSettingsAndRulesImport = viewModel::onConfirmSettingsAndRulesImport,
            onDismissSettingsAndRulesImport = viewModel::onDismissSettingsAndRulesImport,
            onOpenAppLockClick = onOpenAppLockClick,
            onOpenAppIconDisguiseClick = onOpenAppIconDisguiseClick,
            onSelectLeftSwipeAction = viewModel::onSelectLeftSwipeAction,
            onSelectRightSwipeAction = viewModel::onSelectRightSwipeAction,
            onSelectDefaultInboxTab = viewModel::onSelectDefaultInboxTab,
            onOpenAppNotificationSettings = viewModel::onOpenAppNotificationSettingsClicked,
            onOpenChannelSettings = viewModel::onOpenChannelNotificationSettingsClicked,
            onRequestContactsPermissionClick = viewModel::onRequestContactsPermissionClicked,
            onOpenContactsAppInfoClick = viewModel::onOpenContactsAppInfoClicked,
            onCopyDiagnosticsClick = viewModel::onCopyDiagnosticsClicked,
            onShareDiagnosticsClick = {
                val report = viewModel.buildDiagnosticsReport()
                val shared = shareDiagnosticsReport(context = context, report = report)
                if (!shared) {
                    viewModel.onCopyDiagnosticsClicked()
                }
            },
            onSelectOtpRetention = viewModel::onSelectOtpRetention,
            onSelectPromotionsRetention = viewModel::onSelectPromotionsRetention,
            onSelectBlockedRetention = viewModel::onSelectBlockedRetention,
            onSelectSpamRetention = viewModel::onSelectSpamRetention,
            onToggleKeepUnreadRetention = viewModel::onToggleKeepUnreadRetention,
            onRunRetentionCleanupNow = viewModel::onRunRetentionCleanupNow,
            onDeleteMoveRule = viewModel::onDeleteMoveRule,
            onDeleteCustomFolder = viewModel::onDeleteCustomFolder,
            onRenameCustomFolder = viewModel::onRenameCustomFolder,
            onResortAllMessages = viewModel::onResortAllMessages,
            modifier = modifier,
            onToggleSmsDeliveryReports = viewModel::onToggleSmsDeliveryReports,
            onOpenSpamAndBlockedClick = onOpenSpamAndBlockedClick,
            onToggleWholeAppFlagSecure = { enabled ->
                viewModel.onToggleWholeAppFlagSecure(enabled)
                onWholeAppFlagSecureChanged?.invoke(enabled)
            },
            onToggleIncognitoKeyboard = { enabled ->
                viewModel.onToggleIncognitoKeyboard(enabled)
                onIncognitoKeyboardChanged?.invoke(enabled)
            },
            onDismissRootWarning = viewModel::onDismissRootWarning,
            onRefreshStorageUsage = viewModel::onRefreshStorageUsage,
            onRunDatabaseIntegrityCheck = viewModel::onRunDatabaseIntegrityCheck,
            onRunDatabaseVacuum = viewModel::onRunDatabaseVacuum,
            onClearCaches = viewModel::onClearCachesClicked,
            onClearSelectiveData = viewModel::onClearSelectiveDataConfirmed,
            onEraseAllAppData = {
                viewModel.onRequestEraseAllAppManagedData(
                    isBiometricAvailable = isBiometricAvailableForErase,
                )
            },
            onExportDiagnosticsFileClick = viewModel::onExportDiagnosticsFileClicked,
            onRefreshDatabaseEncryptionStatus = viewModel::onRefreshDatabaseEncryptionStatus,
            onRotateWrappingKeyClick = viewModel::onRotateWrappingKeyClicked,
            onRekeySqlCipherDatabaseClick = viewModel::onRekeySqlCipherDatabaseClicked,
            onSelectOtpClipboardAutoClearSeconds = { seconds ->
                viewModel.onSelectOtpClipboardAutoClearSeconds(seconds)
                onOtpClipboardAutoClearSecondsChanged?.invoke(seconds)
            },
            onToggleSmsSignatureEnabled = viewModel::onToggleSmsSignatureEnabled,
            onSaveGlobalSmsSignature = viewModel::onSaveGlobalSmsSignature,
            onSavePerSimSmsSignature = viewModel::onSavePerSimSmsSignature,
            onToggleAutoDownloadMms = viewModel::onToggleAutoDownloadMms,
            onToggleAutoDownloadMmsWhenRoaming = viewModel::onToggleAutoDownloadMmsWhenRoaming,
            onToggleGroupMmsDefault = viewModel::onToggleGroupMmsDefault,
            onUpdateMoveRule = viewModel::onUpdateMoveRule,
            onSaveKeywordRule = viewModel::onSaveKeywordRule,
            onToggleKeywordRuleEnabled = viewModel::onToggleKeywordRuleEnabled,
            onDeleteKeywordRule = viewModel::onDeleteKeywordRule,
            onToggleHideNotificationPreviews = viewModel::onToggleHideNotificationPreviews,
            onSelectNotificationPreviewPrivacyMode = viewModel::onSelectNotificationPreviewPrivacyMode,
            onSelectRepeatUnreadIntervalMinutes = viewModel::onSelectRepeatUnreadIntervalMinutes,
            onSelectRepeatUnreadMaxCount = viewModel::onSelectRepeatUnreadMaxCount,
            onSelectNotificationActionSlot = viewModel::onSelectNotificationActionSlot,
            onSelectNotificationShadeMuteDuration = viewModel::onSelectNotificationShadeMuteDuration,
            onSelectNotificationShadeSnoozeDuration = viewModel::onSelectNotificationShadeSnoozeDuration,
            onResetNotificationActionSlots = viewModel::onResetNotificationActionSlots,
            onTogglePerSimNotificationChannels = viewModel::onTogglePerSimNotificationChannels,
            onUpdateQuietHours = viewModel::onUpdateQuietHours,
            onToggleAskSimEveryTime = viewModel::onToggleAskSimEveryTime,
            onSelectChatFontSize = viewModel::onSelectChatFontSize,
            onToggleSimpleCharacters = viewModel::onToggleSimpleCharacters,
            onToggleEnterKeySendsMessage = viewModel::onToggleEnterKeySendsMessage,
            onSelectLongSmsToMmsMode = viewModel::onSelectLongSmsToMmsMode,
            onSelectLongSmsToMmsCustomThreshold = viewModel::onSelectLongSmsToMmsCustomThreshold,
            onSelectSmsSendDelay = viewModel::onSelectSmsSendDelay,
            onSelectLeftSwipeOption = viewModel::onSelectLeftSwipeOption,
            onSelectRightSwipeOption = viewModel::onSelectRightSwipeOption,
            onSelectDoubleTapMessageAction = viewModel::onSelectDoubleTapMessageAction,
            onCreateCustomFolder = { viewModel.onCreateCustomFolder(it) },
            onCreateCustomFolderWithStyle = viewModel::onCreateCustomFolder,
            onUpdateCustomFolder = viewModel::onUpdateCustomFolder,
            onOpenCreateCustomFolderDialog = viewModel::onOpenCreateCustomFolderDialog,
            onOpenEditCustomFolderDialog = viewModel::onOpenEditCustomFolderDialog,
            onDismissCustomFolderDialog = viewModel::onDismissCustomFolderDialog,
            onClearCustomFolderEditorError = viewModel::onClearCustomFolderEditorError,
            onMoveCustomFolder = viewModel::onMoveCustomFolder,
            onOpenBatteryOptimizationSettingsClick = viewModel::onOpenBatteryOptimizationSettingsClicked,
            onOpenExactAlarmSettingsClick = viewModel::onOpenExactAlarmSettingsClicked,
            onRefreshSystemHealthClick = viewModel::onRefreshSystemHealthClicked,
            onAddQuickReply = viewModel::onAddQuickReply,
            onEditQuickReply = viewModel::onEditQuickReply,
            onDeleteQuickReply = viewModel::onDeleteQuickReply,
            onResetQuickRepliesToDefaults = viewModel::onResetQuickRepliesToDefaults,
            onRetryQuickReplyMutation = viewModel::onRetryQuickReplyMutation,
            onDismissQuickReplyError = viewModel::onDismissQuickReplyError,
            onSelectInboxPreviewLineDensity = viewModel::onSelectInboxPreviewLineDensity,
            onSelectInboxSortMode = viewModel::onSelectInboxSortMode,
            onToggleShowIphoneReactionsAsEmoji = viewModel::onToggleShowIphoneReactionsAsEmoji,
            onToggleUnansweredNudges = viewModel::onToggleUnansweredNudges,
            onToggleKeepArchivedChatsArchived = viewModel::onToggleKeepArchivedChatsArchived,
            onToggleAwayModeEnabled = viewModel::onToggleAwayModeEnabled,
            onConfirmAwayModeCarrierCostAndEnable = viewModel::onConfirmAwayModeCarrierCostAndEnable,
            onSelectAwayModePreset = viewModel::onSelectAwayModePreset,
            onSaveAwayModePresetMessage = viewModel::onSaveAwayModePresetMessage,
            onSetAwayModeExpiryDurationMinutes = viewModel::onSetAwayModeExpiryDurationMinutes,
            onSelectAwayModeAudienceScope = viewModel::onSelectAwayModeAudienceScope,
            onAddAwayModeDoNotReplyExclusion = viewModel::onAddAwayModeDoNotReplyExclusion,
            onRemoveAwayModeDoNotReplyExclusion = viewModel::onRemoveAwayModeDoNotReplyExclusion,
            onSelectAwayModeCooldownMinutes = viewModel::onSelectAwayModeCooldownMinutes,
            onToggleAwayModePauseWhileRoaming = viewModel::onToggleAwayModePauseWhileRoaming,
            onToggleAwayModeSimEnabled = viewModel::onToggleAwayModeSimEnabled,
            onUpsertAwayModeScheduleRule = viewModel::onUpsertAwayModeScheduleRule,
            onConfirmAwayModeCarrierCostAndUpsertScheduleRule =
                viewModel::onConfirmAwayModeCarrierCostAndUpsertScheduleRule,
            onToggleAwayModeScheduleRuleEnabled = viewModel::onToggleAwayModeScheduleRuleEnabled,
            onConfirmAwayModeCarrierCostAndEnableScheduleRule =
                viewModel::onConfirmAwayModeCarrierCostAndEnableScheduleRule,
            onDeleteAwayModeScheduleRule = viewModel::onDeleteAwayModeScheduleRule,
            onClearAwayModeReplyLog = viewModel::onClearAwayModeReplyLog,
            onPickAwayModeExclusionContactClick = launchAwayModeExclusionContactPicker,
            onSelectAwayModeMultiNumberContact = viewModel::onSelectAwayModeMultiNumberContact,
            onDismissAwayModeMultiNumberContactDialog = viewModel::onDismissAwayModeMultiNumberContactDialog,
            onAwayModePickedExclusionEventConsumed = viewModel::onAwayModePickedExclusionEventConsumed,
            smartSortingEditorActions = smartSortingEditorActions,
            smsParserTesterActions = smsParserTesterActions,
            onClearPromoOptOut = viewModel::clearPromoOptOut,
            onSnackbarEventConsumed = viewModel::onSnackbarEventConsumed,
        )

        val canShowErasePinOverlay = isPinConfigured || (authSessionManager != null && authOrchestrator != null)
        if (showErasePinSheet && canShowErasePinOverlay) {
            SettingsEraseAllPinOverlay(
                authSessionManager = authSessionManager,
                authOrchestrator = authOrchestrator,
                remainingThrottleSeconds = effectiveErasePinThrottleSeconds,
                isBiometricAvailable = isBiometricAvailableForErase,
                errorMessage = erasePinError,
                failedMessage = eraseAuthFailedMessage,
                onDismiss = {
                    showErasePinSheet = false
                    erasePinError = null
                    viewModel.onEraseAllAuthenticationCancelled()
                },
                onRetryBiometric = {
                    showErasePinSheet = false
                    triggerEraseAllAuthentication()
                },
                onAuthenticated = {
                    showErasePinSheet = false
                    erasePinError = null
                    viewModel.onEraseAllAuthenticationSucceeded()
                },
                onPinError = { message ->
                    erasePinError = message
                    erasePinThrottleSeconds = viewModel.remainingEraseAllPinThrottleSeconds()
                },
                verifyPin = { candidate ->
                    if (uiState.hasConfiguredPinForErasure) {
                        viewModel.verifyPinForDataErasure(candidate)
                    } else {
                        authSessionManager?.verifyPinForAction(candidate) ?: false
                    }
                },
            )
        }
    }
}

@Composable
@Suppress("CyclomaticComplexMethod", "LongParameterList")
fun SettingsScreen(
    uiState: SettingsUiState,
    onBackClick: (() -> Unit)?,
    onRestoreDefaultSmsClick: () -> Unit,
    onOpenAppInfoClick: () -> Unit,
    onRetryRolePromptClick: () -> Unit,
    onToggleOemGuide: () -> Unit,
    onSelectOemSkin: (OemSkin) -> Unit,
    onSelectThemePreference: (ThemePreference) -> Unit = {},
    onToggleDynamicColor: (Boolean) -> Unit = {},
    showDynamicColorToggle: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
    onOpenVaultAndRecycleBinClick: (() -> Unit)? = null,
    hideVaultEntryPoints: Boolean = false,
    onOpenBackupClick: (() -> Unit)? = null,
    onExportSettingsAndRulesClick: (() -> Unit)? = null,
    onImportSettingsAndRulesClick: (() -> Unit)? = null,
    onConfirmSettingsAndRulesImport: () -> Unit = {},
    onDismissSettingsAndRulesImport: () -> Unit = {},
    onOpenAppLockClick: (() -> Unit)? = null,
    onOpenAppIconDisguiseClick: (() -> Unit)? = null,
    onSelectLeftSwipeAction: (InboxSwipeAction) -> Unit = {},
    onSelectRightSwipeAction: (InboxSwipeAction) -> Unit = {},
    onSelectDefaultInboxTab: (InboxFilterTab) -> Unit = {},
    onOpenAppNotificationSettings: () -> Unit = {},
    onOpenChannelSettings: (String) -> Unit = {},
    onRequestContactsPermissionClick: () -> Unit = {},
    onOpenContactsAppInfoClick: () -> Unit = {},
    onCopyDiagnosticsClick: () -> Unit = {},
    onShareDiagnosticsClick: () -> Unit = {},
    onSelectOtpRetention: (OtpRetentionWindow) -> Unit = {},
    onSelectPromotionsRetention: (FolderRetentionWindow) -> Unit = {},
    onSelectBlockedRetention: (FolderRetentionWindow) -> Unit = {},
    onSelectSpamRetention: (FolderRetentionWindow) -> Unit = {},
    onToggleKeepUnreadRetention: (Boolean) -> Unit = {},
    onRunRetentionCleanupNow: () -> Unit = {},
    onDeleteMoveRule: (String) -> Unit = {},
    onDeleteCustomFolder: (folderId: String, folderName: String) -> Unit = { _, _ -> },
    onRenameCustomFolder: (oldName: String, newName: String) -> Unit = { _, _ -> },
    onResortAllMessages: () -> Unit = {},
    modifier: Modifier = Modifier,
    onToggleSmsDeliveryReports: (Boolean) -> Unit = {},
    onOpenSpamAndBlockedClick: (() -> Unit)? = null,
    onToggleWholeAppFlagSecure: (Boolean) -> Unit = {},
    onToggleIncognitoKeyboard: (Boolean) -> Unit = {},
    onDismissRootWarning: () -> Unit = {},
    onRefreshStorageUsage: () -> Unit = {},
    onRunDatabaseIntegrityCheck: () -> Unit = {},
    onRunDatabaseVacuum: () -> Unit = {},
    onClearCaches: () -> Unit = {},
    onClearSelectiveData: (Set<SelectiveClearTarget>) -> Unit = {},
    onEraseAllAppData: () -> Unit = {},
    onExportDiagnosticsFileClick: () -> Unit = {},
    onRefreshDatabaseEncryptionStatus: () -> Unit = {},
    onRotateWrappingKeyClick: () -> Unit = {},
    onRekeySqlCipherDatabaseClick: () -> Unit = {},
    onSelectOtpClipboardAutoClearSeconds: (Int) -> Unit = {},
    onToggleSmsSignatureEnabled: (Boolean) -> Unit = {},
    onSaveGlobalSmsSignature: (String) -> Unit = {},
    onSavePerSimSmsSignature: (subscriptionId: Int, signature: String) -> Unit = { _, _ -> },
    onToggleAutoDownloadMms: (Boolean) -> Unit = {},
    onToggleAutoDownloadMmsWhenRoaming: (Boolean) -> Unit = {},
    onUpdateMoveRule: (
        ruleId: String,
        destinationCategory: SmsCategory,
        scope: RuleScope,
        customFolderName: String?,
    ) -> Unit = { _, _, _, _ -> },
    onSaveKeywordRule: (
        ruleId: String?,
        keyword: String,
        matchStrategy: KeywordRuleMatchStrategy,
        destinationCategory: SmsCategory,
        customFolderName: String?,
    ) -> Unit = { _, _, _, _, _ -> },
    onToggleKeywordRuleEnabled: (String, Boolean) -> Unit = { _, _ -> },
    onDeleteKeywordRule: (String) -> Unit = {},
    onToggleHideNotificationPreviews: (Boolean) -> Unit = {},
    onSelectNotificationPreviewPrivacyMode: (NotificationPreviewPrivacyMode) -> Unit = { mode ->
        onToggleHideNotificationPreviews(mode == NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT)
    },
    onSelectRepeatUnreadIntervalMinutes: (Int) -> Unit = {},
    onSelectRepeatUnreadMaxCount: (Int) -> Unit = {},
    onSelectNotificationActionSlot: (Int, NotificationActionSlotOption) -> Unit = { _, _ -> },
    onSelectNotificationShadeMuteDuration: (NotificationShadeMuteDuration) -> Unit = {},
    onSelectNotificationShadeSnoozeDuration: (NotificationShadeSnoozeDuration) -> Unit = {},
    onResetNotificationActionSlots: () -> Unit = {},
    onTogglePerSimNotificationChannels: (Boolean) -> Unit = {},
    onUpdateQuietHours: (QuietHoursConfig) -> Unit = {},
    onToggleAskSimEveryTime: (Boolean) -> Unit = {},
    onSelectChatFontSize: (ChatFontSizeOption) -> Unit = {},
    onToggleSimpleCharacters: (Boolean) -> Unit = {},
    onToggleEnterKeySendsMessage: (Boolean) -> Unit = {},
    onSelectLongSmsToMmsMode: (LongSmsToMmsModeOption) -> Unit = {},
    onSelectLongSmsToMmsCustomThreshold: (Int) -> Unit = {},
    onSelectSmsSendDelay: (SmsSendDelayOption) -> Unit = {},
    onSelectLeftSwipeOption: (SwipeActionUiOption) -> Unit = { option ->
        option.coreAction?.let(onSelectLeftSwipeAction)
    },
    onSelectRightSwipeOption: (SwipeActionUiOption) -> Unit = { option ->
        option.coreAction?.let(onSelectRightSwipeAction)
    },
    onSelectDoubleTapMessageAction: (ConversationDoubleTapAction) -> Unit = {},
    onToggleGroupMmsDefault: (Boolean) -> Unit = {},
    onCreateCustomFolder: (String) -> Unit = {},
    onCreateCustomFolderWithStyle: ((name: String, iconKey: String?, accentColorKey: String?) -> Unit)? = null,
    onUpdateCustomFolder: (
        (
            folderId: String,
            oldName: String,
            newName: String,
            iconKey: String?,
            accentColorKey: String?,
        ) -> Unit
    )? = null,
    onOpenCreateCustomFolderDialog: (() -> Unit)? = null,
    onOpenEditCustomFolderDialog: ((CustomFolderSummary) -> Unit)? = null,
    onDismissCustomFolderDialog: (() -> Unit)? = null,
    onClearCustomFolderEditorError: (() -> Unit)? = null,
    onMoveCustomFolder: (folderId: String, moveUp: Boolean) -> Unit = { _, _ -> },
    onOpenBatteryOptimizationSettingsClick: () -> Unit = {},
    onOpenExactAlarmSettingsClick: () -> Unit = {},
    onRefreshSystemHealthClick: () -> Unit = {},
    onAddQuickReply: (String) -> Unit = {},
    onEditQuickReply: (index: Int, newText: String) -> Unit = { _, _ -> },
    onDeleteQuickReply: (index: Int) -> Unit = {},
    onResetQuickRepliesToDefaults: () -> Unit = {},
    onRetryQuickReplyMutation: (() -> Unit)? = null,
    onDismissQuickReplyError: (() -> Unit)? = null,
    onSelectInboxPreviewLineDensity: (InboxPreviewLineDensityOption) -> Unit = {},
    onSelectInboxSortMode: (InboxSortMode) -> Unit = {},
    onToggleShowIphoneReactionsAsEmoji: (Boolean) -> Unit = {},
    onToggleUnansweredNudges: (Boolean) -> Unit = {},
    onToggleKeepArchivedChatsArchived: (Boolean) -> Unit = {},
    onToggleAwayModeEnabled: (Boolean) -> Unit = {},
    onConfirmAwayModeCarrierCostAndEnable: () -> Unit = {},
    onSelectAwayModePreset: (AwayModePreset) -> Unit = {},
    onSaveAwayModePresetMessage: (AwayModePreset, String) -> Unit = { _, _ -> },
    onSetAwayModeExpiryDurationMinutes: (Int?) -> Unit = {},
    onSelectAwayModeAudienceScope: (AwayModeAudienceScope) -> Unit = {},
    onAddAwayModeDoNotReplyExclusion: (String) -> Unit = {},
    onRemoveAwayModeDoNotReplyExclusion: (String) -> Unit = {},
    onSelectAwayModeCooldownMinutes: (Int) -> Unit = {},
    onToggleAwayModePauseWhileRoaming: (Boolean) -> Unit = {},
    onToggleAwayModeSimEnabled: (subscriptionId: Int, enabled: Boolean) -> Unit = { _, _ -> },
    onUpsertAwayModeScheduleRule: (AwayModeScheduleRule) -> Unit = {},
    onConfirmAwayModeCarrierCostAndUpsertScheduleRule: (AwayModeScheduleRule) -> Unit = {},
    onToggleAwayModeScheduleRuleEnabled: (ruleId: String, enabled: Boolean) -> Unit = { _, _ -> },
    onConfirmAwayModeCarrierCostAndEnableScheduleRule: (ruleId: String) -> Unit = {},
    onDeleteAwayModeScheduleRule: (ruleId: String) -> Unit = {},
    onClearAwayModeReplyLog: () -> Unit = {},
    onPickAwayModeExclusionContactClick: () -> Unit = {},
    onSelectAwayModeMultiNumberContact: (ContactSummary) -> Unit = {},
    onDismissAwayModeMultiNumberContactDialog: () -> Unit = {},
    onAwayModePickedExclusionEventConsumed: (Long) -> Unit = {},
    smartSortingEditorActions: SmartSortingEditorActions? = null,
    smsParserTesterActions: SmsParserTesterActions? = null,
    onClearPromoOptOut: (String) -> Unit = {},
    onSnackbarEventConsumed: (Long) -> Unit = {},
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val accessibilityManager = LocalAccessibilityManager.current
    val latestOnSnackbarEventConsumed by rememberUpdatedState(onSnackbarEventConsumed)
    LaunchedEffect(uiState.snackbarEvent?.id) {
        val event = uiState.snackbarEvent ?: return@LaunchedEffect
        val message = event.message.takeIf { it.isNotBlank() }
        try {
            if (message != null) {
                snackbarHostState.currentSnackbarData?.dismiss()
                if (event.actionLabel != null && event.onAction != null) {
                    val result =
                        showAccessibleActionSnackbar(
                            snackbarHostState = snackbarHostState,
                            accessibilityManager = accessibilityManager,
                            message = message,
                            actionLabel = event.actionLabel,
                        )
                    if (result == SnackbarResult.ActionPerformed) {
                        event.onAction.invoke()
                    }
                } else {
                    snackbarHostState.showSnackbar(message)
                }
            }
        } finally {
            latestOnSnackbarEventConsumed(event.id)
        }
    }

    var currentSubScreen by rememberSaveable { mutableStateOf(SettingsSubScreen.HUB) }
    var parentSubScreen by rememberSaveable { mutableStateOf(SettingsSubScreen.HUB) }
    var pendingScrollTargetKey by rememberSaveable { mutableStateOf<String?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var hasUnsavedSmsSignatureChanges by rememberSaveable { mutableStateOf(false) }
    var showDiscardSmsSignatureDialog by rememberSaveable { mutableStateOf(false) }
    var hasUnsavedAwayModeChanges by rememberSaveable { mutableStateOf(false) }
    var showDiscardAwayModeDialog by rememberSaveable { mutableStateOf(false) }
    val smartSortingLocalModalState = rememberSmartSortingLocalModalState()
    val listState = rememberLazyListState()

    fun navigateToSubScreen(
        target: SettingsSubScreen,
        from: SettingsSubScreen = currentSubScreen,
        targetItemKey: String? = null,
    ) {
        hasUnsavedSmsSignatureChanges = false
        hasUnsavedAwayModeChanges = false
        parentSubScreen = from
        pendingScrollTargetKey = targetItemKey
        currentSubScreen = target
    }

    fun navigateBackSubScreen() {
        hasUnsavedSmsSignatureChanges = false
        hasUnsavedAwayModeChanges = false
        pendingScrollTargetKey = null
        val target = parentSubScreen
        currentSubScreen = target
        parentSubScreen = target.defaultParent()
    }

    fun requestNavigateBackSubScreen() {
        when {
            currentSubScreen == SettingsSubScreen.SMS_SIGNATURES && hasUnsavedSmsSignatureChanges -> {
                showDiscardSmsSignatureDialog = true
            }
            currentSubScreen == SettingsSubScreen.AUTO_REPLY && hasUnsavedAwayModeChanges -> {
                showDiscardAwayModeDialog = true
            }
            else -> navigateBackSubScreen()
        }
    }

    BackHandler(enabled = currentSubScreen != SettingsSubScreen.HUB || searchQuery.isNotBlank()) {
        if (currentSubScreen != SettingsSubScreen.HUB) {
            requestNavigateBackSubScreen()
        } else {
            searchQuery = ""
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier =
                    Modifier
                        .testTag(SettingsTestTags.SETTINGS_STATUS_ANNOUNCEMENT)
                        .semantics { liveRegion = LiveRegionMode.Polite },
            )
        },
        topBar = {
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.align(Alignment.CenterVertically),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val isSubScreen = currentSubScreen != SettingsSubScreen.HUB
                    if (isSubScreen || onBackClick != null) {
                        IconButton(
                            onClick = {
                                if (isSubScreen) {
                                    requestNavigateBackSubScreen()
                                } else {
                                    onBackClick?.invoke()
                                }
                            },
                            modifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .then(
                                        if (isSubScreen) {
                                            Modifier.testTag(SettingsTestTags.SETTINGS_SUBSCREEN_BACK_BUTTON)
                                        } else {
                                            Modifier
                                        },
                                    ),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.vault_bin_nav_back),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Text(
                        text = currentSubScreen.titleText(),
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Box(modifier = Modifier.align(Alignment.CenterVertically)) {
                    OfflinePrivateBadge()
                }
            }
        },
    ) { innerPadding ->
        val snackbarClearance = if (snackbarHostState.currentSnackbarData != null) 88.dp else 0.dp
        val isSearching = searchQuery.isNotBlank()
        val effectiveVaultAndBinClick = if (hideVaultEntryPoints) null else onOpenVaultAndRecycleBinClick
        val callbackAvailability =
            SettingsCallbackAvailability(
                hasAppLock = onOpenAppLockClick != null,
                hasAppIconDisguise = onOpenAppIconDisguiseClick != null,
                hasVaultAndBin = effectiveVaultAndBinClick != null,
                hasSpamAndBlocked = onOpenSpamAndBlockedClick != null,
                hasBackup = onOpenBackupClick != null,
                hasSettingsAndRulesTransfer =
                    onExportSettingsAndRulesClick != null && onImportSettingsAndRulesClick != null,
            )
        LaunchedEffect(currentSubScreen, isSearching) {
            val targetKey = pendingScrollTargetKey
            val targetIndex =
                if (targetKey != null) {
                    settingsSubScreenItemKeys(currentSubScreen, uiState, callbackAvailability)
                        .indexOf(targetKey)
                        .takeIf { it >= 0 }
                        ?: 0
                } else {
                    0
                }
            listState.scrollToItem(targetIndex)
            pendingScrollTargetKey = null
        }
        val summaries = SettingsHubSummaries(uiState = uiState)

        val isHubSearching = isSearching && currentSubScreen == SettingsSubScreen.HUB
        val visibility =
            if (isHubSearching) {
                evaluateSettingsSearchVisibility(
                    searchQuery = searchQuery,
                    uiState = uiState,
                    hasAppLockCallback = callbackAvailability.hasAppLock,
                    hasVaultAndBinCallback = callbackAvailability.hasVaultAndBin,
                    hasSpamAndBlockedCallback = callbackAvailability.hasSpamAndBlocked,
                    hasBackupCallback = callbackAvailability.hasBackup,
                    hasAppIconDisguiseCallback = callbackAvailability.hasAppIconDisguise,
                    hasSettingsAndRulesTransferCallback = callbackAvailability.hasSettingsAndRulesTransfer,
                )
            } else {
                SettingsSearchVisibility.EMPTY
            }
        val searchResults =
            if (isHubSearching && visibility.hasAnyMatch) {
                buildSettingsSearchResults(
                    visibility = visibility,
                    onOpenAppLockClick = onOpenAppLockClick,
                    onOpenVaultAndRecycleBinClick = effectiveVaultAndBinClick,
                    onOpenSpamAndBlockedClick = onOpenSpamAndBlockedClick,
                    onOpenBackupClick = onOpenBackupClick,
                    onOpenAppIconDisguiseClick = onOpenAppIconDisguiseClick,
                )
            } else {
                emptyList()
            }

        val usesSegmentedCardList =
            currentSubScreen == SettingsSubScreen.SMART_SORTING_RULES ||
                currentSubScreen == SettingsSubScreen.PROMO_OPT_OUTS
        val listContainerModifier =
            Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(bottom = snackbarClearance)
                .then(
                    when (currentSubScreen) {
                        SettingsSubScreen.PROMO_OPT_OUTS ->
                            Modifier.testTag(SettingsPromoOptOutsTestTags.SECTION)
                        SettingsSubScreen.SMART_SORTING_RULES ->
                            Modifier.testTag(SettingsTestTags.SETTINGS_SMART_SORTING_CARD)
                        else -> Modifier
                    },
                )

        Box(modifier = listContainerModifier) {
            LazyColumn(
                state = listState,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .testTag(SettingsTestTags.SETTINGS_HUB_LIST),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement =
                    if (usesSegmentedCardList) {
                        Arrangement.Top
                    } else {
                        Arrangement.spacedBy(16.dp)
                    },
            ) {
                when (currentSubScreen) {
                    SettingsSubScreen.HUB -> {
                        item(
                            key = "settings_search_bar",
                            contentType = SettingsListContentType.SEARCH_BAR,
                        ) {
                            SettingsSearchBar(
                                query = searchQuery,
                                onQueryChange = { searchQuery = it },
                            )
                        }

                        if (isSearching) {
                            if (!visibility.hasAnyMatch) {
                                item(
                                    key = "settings_search_empty",
                                    contentType = SettingsListContentType.SEARCH_EMPTY_STATE,
                                ) {
                                    SettingsSearchEmptyState(query = searchQuery.trim())
                                }
                            } else {
                                items(
                                    items = searchResults,
                                    key = { "search_result_${it.key}" },
                                    contentType = { SettingsListContentType.DRILL_DOWN_CARD },
                                ) { result ->
                                    SettingsSubScreenDrillDownCard(
                                        title = result.title,
                                        summary = result.categoryTitle,
                                        testTag = SettingsTestTags.searchResultItem(result.key),
                                        onClick = {
                                            searchQuery = ""
                                            val direct = result.directAction
                                            if (direct != null) {
                                                direct()
                                            } else {
                                                navigateToSubScreen(
                                                    target = result.targetSubScreen,
                                                    from = SettingsSubScreen.HUB,
                                                    targetItemKey = result.targetItemKey,
                                                )
                                            }
                                        },
                                    )
                                }
                            }
                        } else {
                            // Conditional urgent status banners only when action is required
                            if (!uiState.isSmsRoleHeld) {
                                item(
                                    key = "hub_urgent_default_sms",
                                    contentType = SettingsListContentType.DEFAULT_SMS_ROLE_CARD,
                                ) {
                                    SettingsDefaultSmsRoleCard(
                                        uiState = uiState,
                                        onRestoreDefaultSmsClick = onRestoreDefaultSmsClick,
                                    )
                                }
                                if (uiState.showRestrictedUnlockGuide) {
                                    item(
                                        key = "hub_urgent_restricted_unlock",
                                        contentType = SettingsListContentType.RESTRICTED_UNLOCK_CARD,
                                    ) {
                                        SettingsRestrictedUnlockChecklistCard(
                                            uiState = uiState,
                                            onToggleOemGuide = onToggleOemGuide,
                                            onSelectOemSkin = onSelectOemSkin,
                                            onOpenAppInfoClick = onOpenAppInfoClick,
                                            onRetryRolePromptClick = onRetryRolePromptClick,
                                        )
                                    }
                                }
                            }

                            if (uiState.rootTamperStatus.isRiskDetected && !uiState.isRootWarningDismissed) {
                                item(
                                    key = "hub_urgent_root_warning",
                                    contentType = SettingsListContentType.ROOT_WARNING_BANNER,
                                ) {
                                    SettingsRootTamperWarningBanner(
                                        indicators = uiState.rootTamperStatus.indicators,
                                        onDismiss = onDismissRootWarning,
                                    )
                                }
                            }

                            if (!uiState.isContactsGranted) {
                                item(
                                    key = "hub_urgent_contacts",
                                    contentType = SettingsListContentType.CONTACTS_CARD,
                                ) {
                                    SettingsContactsCard(
                                        hasRequestedContactsPermission = uiState.hasRequestedContactsPermission,
                                        onRequestContactsPermissionClick = onRequestContactsPermissionClick,
                                        onOpenContactsAppInfoClick = onOpenContactsAppInfoClick,
                                    )
                                }
                            }

                            item(
                                key = "hub_card_appearance_inbox",
                                contentType = SettingsListContentType.HUB_CATEGORY_CARD,
                            ) {
                                SettingsHubCategoryCard(
                                    title = stringResource(R.string.settings_section_appearance_inbox),
                                    summary = summaries.appearanceInbox,
                                    icon = Icons.Filled.Palette,
                                    cardTestTag = SettingsTestTags.SETTINGS_HUB_CARD_APPEARANCE_INBOX,
                                    headingTestTag = SettingsTestTags.SETTINGS_SECTION_APPEARANCE_INBOX,
                                    onClick = {
                                        navigateToSubScreen(
                                            target = SettingsSubScreen.APPEARANCE_INBOX,
                                            from = SettingsSubScreen.HUB,
                                        )
                                    },
                                )
                            }

                            item(
                                key = "hub_card_messaging",
                                contentType = SettingsListContentType.HUB_CATEGORY_CARD,
                            ) {
                                SettingsHubCategoryCard(
                                    title = stringResource(R.string.settings_section_messaging),
                                    summary = summaries.messagingSim,
                                    icon = Icons.Filled.ChatBubbleOutline,
                                    cardTestTag = SettingsTestTags.SETTINGS_HUB_CARD_MESSAGING,
                                    headingTestTag = SettingsTestTags.SETTINGS_SECTION_MESSAGING,
                                    onClick = {
                                        navigateToSubScreen(
                                            target = SettingsSubScreen.MESSAGING_SIM,
                                            from = SettingsSubScreen.HUB,
                                        )
                                    },
                                )
                            }

                            item(
                                key = "hub_card_notifications",
                                contentType = SettingsListContentType.HUB_CATEGORY_CARD,
                            ) {
                                SettingsHubCategoryCard(
                                    title = stringResource(R.string.settings_section_notifications),
                                    summary = summaries.notifications,
                                    icon = Icons.Filled.NotificationsNone,
                                    cardTestTag = SettingsTestTags.SETTINGS_HUB_CARD_NOTIFICATIONS,
                                    headingTestTag = SettingsTestTags.SETTINGS_SECTION_NOTIFICATIONS,
                                    onClick = {
                                        navigateToSubScreen(
                                            target = SettingsSubScreen.NOTIFICATIONS,
                                            from = SettingsSubScreen.HUB,
                                        )
                                    },
                                )
                            }

                            item(
                                key = "hub_card_privacy_security",
                                contentType = SettingsListContentType.HUB_CATEGORY_CARD,
                            ) {
                                SettingsHubCategoryCard(
                                    title = stringResource(R.string.settings_section_privacy_security),
                                    summary = summaries.privacySecurity,
                                    icon = Icons.Filled.Shield,
                                    cardTestTag = SettingsTestTags.SETTINGS_HUB_CARD_PRIVACY_SECURITY,
                                    headingTestTag = SettingsTestTags.SETTINGS_SECTION_PRIVACY_SECURITY,
                                    onClick = {
                                        navigateToSubScreen(
                                            target = SettingsSubScreen.PRIVACY_SECURITY,
                                            from = SettingsSubScreen.HUB,
                                        )
                                    },
                                )
                            }

                            item(
                                key = "hub_card_backup_storage",
                                contentType = SettingsListContentType.HUB_CATEGORY_CARD,
                            ) {
                                SettingsHubCategoryCard(
                                    title = stringResource(R.string.settings_section_backup_storage),
                                    summary = summaries.backupStorage,
                                    icon = Icons.Filled.Storage,
                                    cardTestTag = SettingsTestTags.SETTINGS_HUB_CARD_BACKUP_STORAGE,
                                    headingTestTag = SettingsTestTags.SETTINGS_SECTION_BACKUP_STORAGE,
                                    onClick = {
                                        navigateToSubScreen(
                                            target = SettingsSubScreen.BACKUP_STORAGE,
                                            from = SettingsSubScreen.HUB,
                                        )
                                    },
                                )
                            }

                            item(
                                key = "hub_card_advanced",
                                contentType = SettingsListContentType.HUB_CATEGORY_CARD,
                            ) {
                                SettingsHubCategoryCard(
                                    title = stringResource(R.string.settings_section_advanced),
                                    summary = summaries.advanced,
                                    icon = Icons.Filled.Build,
                                    cardTestTag = SettingsTestTags.SETTINGS_HUB_CARD_ADVANCED,
                                    headingTestTag = SettingsTestTags.SETTINGS_SECTION_ADVANCED,
                                    onClick = {
                                        navigateToSubScreen(
                                            target = SettingsSubScreen.ADVANCED_MAINTENANCE,
                                            from = SettingsSubScreen.HUB,
                                        )
                                    },
                                )
                            }

                            item(
                                key = "hub_card_about_support",
                                contentType = SettingsListContentType.HUB_CATEGORY_CARD,
                            ) {
                                val healthChecklist = uiState.systemHealthChecklist
                                SettingsHubCategoryCard(
                                    title = stringResource(R.string.settings_section_about_support),
                                    summary = summaries.aboutSupport,
                                    icon = Icons.Filled.Info,
                                    cardTestTag = SettingsTestTags.SETTINGS_HUB_CARD_ABOUT_SUPPORT,
                                    headingTestTag = SettingsTestTags.SETTINGS_SECTION_ABOUT_SUPPORT,
                                    trailingContent =
                                        if (healthChecklist.warningCount > 0) {
                                            {
                                                SettingsHubHealthWarningBadge(
                                                    warningCount = healthChecklist.warningCount,
                                                    hasCritical = healthChecklist.criticalCount > 0,
                                                )
                                            }
                                        } else {
                                            null
                                        },
                                    onClick = {
                                        navigateToSubScreen(
                                            target = SettingsSubScreen.ABOUT_SUPPORT,
                                            from = SettingsSubScreen.HUB,
                                        )
                                    },
                                )
                            }
                        }
                    }

                    SettingsSubScreen.APPEARANCE_INBOX -> {
                        appearanceInboxSubScreenItems(
                            uiState = uiState,
                            summaries = summaries,
                            showDynamicColorToggle = showDynamicColorToggle,
                            onSelectThemePreference = onSelectThemePreference,
                            onSelectChatFontSize = onSelectChatFontSize,
                            onToggleDynamicColor = onToggleDynamicColor,
                            onSelectLeftSwipeOption = onSelectLeftSwipeOption,
                            onSelectRightSwipeOption = onSelectRightSwipeOption,
                            onSelectDoubleTapMessageAction = onSelectDoubleTapMessageAction,
                            onSelectDefaultInboxTab = onSelectDefaultInboxTab,
                            onSelectInboxPreviewLineDensity = onSelectInboxPreviewLineDensity,
                            onSelectInboxSortMode = onSelectInboxSortMode,
                            onToggleShowIphoneReactionsAsEmoji = onToggleShowIphoneReactionsAsEmoji,
                            onToggleUnansweredNudges = onToggleUnansweredNudges,
                            onToggleKeepArchivedChatsArchived = onToggleKeepArchivedChatsArchived,
                            onOpenSmartSorting = {
                                navigateToSubScreen(
                                    target = SettingsSubScreen.SMART_SORTING_RULES,
                                    from = SettingsSubScreen.APPEARANCE_INBOX,
                                )
                            },
                        )
                    }

                    SettingsSubScreen.MESSAGING_SIM -> {
                        messagingSimSubScreenItems(
                            uiState = uiState,
                            summaries = summaries,
                            onRestoreDefaultSmsClick = onRestoreDefaultSmsClick,
                            onToggleOemGuide = onToggleOemGuide,
                            onSelectOemSkin = onSelectOemSkin,
                            onOpenAppInfoClick = onOpenAppInfoClick,
                            onRetryRolePromptClick = onRetryRolePromptClick,
                            onToggleSmsDeliveryReports = onToggleSmsDeliveryReports,
                            onToggleSimpleCharacters = onToggleSimpleCharacters,
                            onToggleEnterKeySendsMessage = onToggleEnterKeySendsMessage,
                            onSelectLongSmsToMmsMode = onSelectLongSmsToMmsMode,
                            onSelectLongSmsToMmsCustomThreshold = onSelectLongSmsToMmsCustomThreshold,
                            onSelectSmsSendDelay = onSelectSmsSendDelay,
                            onToggleAskSimEveryTime = onToggleAskSimEveryTime,
                            onToggleAutoDownloadMms = onToggleAutoDownloadMms,
                            onToggleAutoDownloadMmsWhenRoaming = onToggleAutoDownloadMmsWhenRoaming,
                            onToggleGroupMmsDefault = onToggleGroupMmsDefault,
                            onOpenSmsSignatures = {
                                navigateToSubScreen(
                                    target = SettingsSubScreen.SMS_SIGNATURES,
                                    from = SettingsSubScreen.MESSAGING_SIM,
                                )
                            },
                            onOpenQuickReplies = {
                                navigateToSubScreen(
                                    target = SettingsSubScreen.QUICK_REPLIES,
                                    from = SettingsSubScreen.MESSAGING_SIM,
                                )
                            },
                            onOpenAutoReply = {
                                navigateToSubScreen(
                                    target = SettingsSubScreen.AUTO_REPLY,
                                    from = SettingsSubScreen.MESSAGING_SIM,
                                )
                            },
                        )
                    }

                    SettingsSubScreen.NOTIFICATIONS -> {
                        notificationsSubScreenItems(
                            uiState = uiState,
                            summaries = summaries,
                            onOpenAppNotificationSettings = onOpenAppNotificationSettings,
                            onOpenChannelSettings = onOpenChannelSettings,
                            onToggleHideNotificationPreviews = onToggleHideNotificationPreviews,
                            onSelectNotificationPreviewPrivacyMode = onSelectNotificationPreviewPrivacyMode,
                            onOpenRepeatUnreadAlerts = {
                                navigateToSubScreen(
                                    target = SettingsSubScreen.REPEAT_UNREAD_ALERTS,
                                    from = SettingsSubScreen.NOTIFICATIONS,
                                )
                            },
                            onOpenNotificationActionButtons = {
                                navigateToSubScreen(
                                    target = SettingsSubScreen.NOTIFICATION_ACTION_BUTTONS,
                                    from = SettingsSubScreen.NOTIFICATIONS,
                                )
                            },
                            onOpenQuietHours = {
                                navigateToSubScreen(
                                    target = SettingsSubScreen.QUIET_HOURS,
                                    from = SettingsSubScreen.NOTIFICATIONS,
                                )
                            },
                            onOpenPerSimNotificationChannels = {
                                navigateToSubScreen(
                                    target = SettingsSubScreen.PER_SIM_NOTIFICATION_CHANNELS,
                                    from = SettingsSubScreen.NOTIFICATIONS,
                                )
                            },
                            onOpenPromoOptOuts = {
                                navigateToSubScreen(
                                    target = SettingsSubScreen.PROMO_OPT_OUTS,
                                    from = SettingsSubScreen.NOTIFICATIONS,
                                )
                            },
                            onSelectOemSkin = onSelectOemSkin,
                            onOpenBatteryOptimizationSettingsClick = onOpenBatteryOptimizationSettingsClick,
                        )
                    }

                    SettingsSubScreen.PRIVACY_SECURITY -> {
                        privacySecuritySubScreenItems(
                            uiState = uiState,
                            onRequestContactsPermissionClick = onRequestContactsPermissionClick,
                            onOpenContactsAppInfoClick = onOpenContactsAppInfoClick,
                            onDismissRootWarning = onDismissRootWarning,
                            onToggleWholeAppFlagSecure = onToggleWholeAppFlagSecure,
                            onToggleIncognitoKeyboard = onToggleIncognitoKeyboard,
                            onSelectOtpClipboardAutoClearSeconds = onSelectOtpClipboardAutoClearSeconds,
                            onOpenAppLockClick = onOpenAppLockClick,
                            onOpenVaultAndRecycleBinClick = effectiveVaultAndBinClick,
                            onOpenSpamAndBlockedClick = onOpenSpamAndBlockedClick,
                            onOpenAppIconDisguiseClick = onOpenAppIconDisguiseClick,
                        )
                    }

                    SettingsSubScreen.BACKUP_STORAGE -> {
                        backupStorageSubScreenItems(
                            summaries = summaries,
                            onOpenBackupClick = onOpenBackupClick,
                            onExportSettingsAndRulesClick = onExportSettingsAndRulesClick,
                            onImportSettingsAndRulesClick = onImportSettingsAndRulesClick,
                            isSettingsRulesTransferInProgress = uiState.isSettingsRulesTransferInProgress,
                            onOpenAutoDelete = {
                                navigateToSubScreen(
                                    target = SettingsSubScreen.AUTO_DELETE_CLEANUP,
                                    from = SettingsSubScreen.BACKUP_STORAGE,
                                )
                            },
                        )
                    }

                    SettingsSubScreen.ADVANCED_MAINTENANCE -> {
                        advancedMaintenanceSubScreenItems(
                            uiState = uiState,
                            onRefreshDatabaseEncryptionStatus = onRefreshDatabaseEncryptionStatus,
                            onRotateWrappingKeyClick = onRotateWrappingKeyClick,
                            onRekeySqlCipherDatabaseClick = onRekeySqlCipherDatabaseClick,
                            onRefreshStorageUsage = onRefreshStorageUsage,
                            onRunDatabaseIntegrityCheck = onRunDatabaseIntegrityCheck,
                            onRunDatabaseVacuum = onRunDatabaseVacuum,
                            onClearCaches = onClearCaches,
                            onClearSelectiveData = onClearSelectiveData,
                            onEraseAllAppData = onEraseAllAppData,
                        )
                    }

                    SettingsSubScreen.ABOUT_SUPPORT -> {
                        aboutSupportSubScreenItems(
                            uiState = uiState,
                            onCopyDiagnosticsClick = onCopyDiagnosticsClick,
                            onExportDiagnosticsFileClick = onExportDiagnosticsFileClick,
                            onShareDiagnosticsClick = onShareDiagnosticsClick,
                            onRefreshSystemHealthClick = onRefreshSystemHealthClick,
                            onRestoreDefaultSmsClick = onRestoreDefaultSmsClick,
                            onOpenAppNotificationSettings = onOpenAppNotificationSettings,
                            onOpenChannelSettings = onOpenChannelSettings,
                            onOpenBatteryOptimizationSettingsClick = onOpenBatteryOptimizationSettingsClick,
                            onOpenExactAlarmSettingsClick = onOpenExactAlarmSettingsClick,
                            onRequestContactsPermissionClick = onRequestContactsPermissionClick,
                            onOpenContactsAppInfoClick = onOpenContactsAppInfoClick,
                            onOpenBackupClick = onOpenBackupClick,
                            onOpenSmsParserTesterClick = smsParserTesterActions?.onOpen,
                        )
                    }

                    SettingsSubScreen.SMS_SIGNATURES -> {
                        item(
                            key = "subscreen_sms_signatures",
                            contentType = SettingsListContentType.SUBSCREEN_DETAIL_CARD,
                        ) {
                            SettingsSmsSignatureCard(
                                isSignatureEnabled = uiState.isSmsSignatureEnabled,
                                globalSignature = uiState.globalSmsSignature,
                                activeSims = uiState.activeSims,
                                perSimSignatures = uiState.perSimSignatures,
                                onToggleSignatureEnabled = onToggleSmsSignatureEnabled,
                                onSaveGlobalSignature = onSaveGlobalSmsSignature,
                                onSavePerSimSignature = onSavePerSimSmsSignature,
                                onUnsavedChangesChanged = { hasUnsavedSmsSignatureChanges = it },
                            )
                        }
                    }

                    SettingsSubScreen.QUICK_REPLIES -> {
                        item(
                            key = "subscreen_quick_replies",
                            contentType = SettingsListContentType.SUBSCREEN_DETAIL_CARD,
                        ) {
                            SettingsCustomQuickRepliesCard(
                                templates = uiState.quickReplyTemplates,
                                onAddQuickReply = onAddQuickReply,
                                onEditQuickReply = onEditQuickReply,
                                onDeleteQuickReply = onDeleteQuickReply,
                                onResetQuickRepliesToDefaults = onResetQuickRepliesToDefaults,
                                initialExpanded = true,
                                showTitle = false,
                                quickReplyErrorMessage = uiState.quickReplyErrorMessage,
                                onRetryQuickReplyMutation = onRetryQuickReplyMutation,
                                onDismissQuickReplyError = onDismissQuickReplyError,
                            )
                        }
                    }

                    SettingsSubScreen.AUTO_REPLY -> {
                        item(
                            key = "subscreen_auto_reply",
                            contentType = SettingsListContentType.SUBSCREEN_DETAIL_CARD,
                        ) {
                            SettingsAwayModeCard(
                                settings = uiState.awayModeSettings,
                                activeSims = uiState.activeSims,
                                onToggleEnabled = onToggleAwayModeEnabled,
                                onConfirmCarrierCostAndEnable = onConfirmAwayModeCarrierCostAndEnable,
                                onSelectPreset = onSelectAwayModePreset,
                                onSavePresetMessage = onSaveAwayModePresetMessage,
                                onSetExpiryDurationMinutes = onSetAwayModeExpiryDurationMinutes,
                                onSelectAudienceScope = onSelectAwayModeAudienceScope,
                                onAddDoNotReplyExclusion = onAddAwayModeDoNotReplyExclusion,
                                onRemoveDoNotReplyExclusion = onRemoveAwayModeDoNotReplyExclusion,
                                onSelectCooldownMinutes = onSelectAwayModeCooldownMinutes,
                                onTogglePauseWhileRoaming = onToggleAwayModePauseWhileRoaming,
                                onToggleSimEnabled = onToggleAwayModeSimEnabled,
                                replyLog = uiState.awayModeReplyLog,
                                onUpsertScheduleRule = onUpsertAwayModeScheduleRule,
                                onConfirmCarrierCostAndUpsertScheduleRule =
                                onConfirmAwayModeCarrierCostAndUpsertScheduleRule,
                                onToggleScheduleRuleEnabled = onToggleAwayModeScheduleRuleEnabled,
                                onConfirmCarrierCostAndEnableScheduleRule =
                                onConfirmAwayModeCarrierCostAndEnableScheduleRule,
                                onDeleteScheduleRule = onDeleteAwayModeScheduleRule,
                                onClearReplyLog = onClearAwayModeReplyLog,
                                onUnsavedChangesChanged = { hasUnsavedAwayModeChanges = it },
                                pickedExclusionEvent = uiState.awayModePickedExclusionEvent,
                                onPickExclusionContactClick = onPickAwayModeExclusionContactClick,
                                onPickedExclusionEventConsumed = onAwayModePickedExclusionEventConsumed,
                            )
                        }
                    }

                    SettingsSubScreen.AUTO_DELETE_CLEANUP -> {
                        item(
                            key = "subscreen_auto_delete",
                            contentType = SettingsListContentType.SUBSCREEN_DETAIL_CARD,
                        ) {
                            SettingsAutoDeleteCard(
                                preferences = uiState.retentionPreferences,
                                onSelectOtpRetention = onSelectOtpRetention,
                                onSelectPromotionsRetention = onSelectPromotionsRetention,
                                onSelectBlockedRetention = onSelectBlockedRetention,
                                onSelectSpamRetention = onSelectSpamRetention,
                                onRunCleanupNow = onRunRetentionCleanupNow,
                                onToggleKeepUnreadRetention = onToggleKeepUnreadRetention,
                                showTitle = false,
                                onOpenRecycleBinRecovery = effectiveVaultAndBinClick,
                            )
                        }
                    }

                    SettingsSubScreen.SMART_SORTING_RULES -> {
                        val isSmartSortingManagedExternally = smartSortingEditorActions != null
                        val isFolderEditorManagedExternally =
                            isSmartSortingManagedExternally ||
                                uiState.customFolderEditor != null ||
                                onOpenCreateCustomFolderDialog != null ||
                                onOpenEditCustomFolderDialog != null ||
                                onDismissCustomFolderDialog != null
                        smartSortingRulesSubScreenItems(
                            savedMoveRules = uiState.savedMoveRules,
                            savedKeywordRules = uiState.savedKeywordRules,
                            customFolders = uiState.customFolders,
                            onToggleKeywordRuleEnabled = onToggleKeywordRuleEnabled,
                            onMoveCustomFolder = onMoveCustomFolder,
                            onEditMoveRule = { rule ->
                                if (isSmartSortingManagedExternally) {
                                    smartSortingEditorActions.onOpenEditMoveRule(rule)
                                } else {
                                    smartSortingLocalModalState.editingMoveRuleId = rule.ruleId
                                }
                            },
                            onRequestDeleteMoveRule = { ruleId ->
                                if (isSmartSortingManagedExternally) {
                                    smartSortingEditorActions.onRequestDeleteMoveRule(ruleId)
                                } else {
                                    smartSortingLocalModalState.pendingDeleteMoveRuleId = ruleId
                                }
                            },
                            onEditKeywordRule = { kwRule ->
                                if (isSmartSortingManagedExternally) {
                                    smartSortingEditorActions.onOpenEditKeywordRule(kwRule)
                                } else {
                                    smartSortingLocalModalState.editingKeywordRuleId = kwRule.ruleId
                                    smartSortingLocalModalState.showKeywordRuleEditor = true
                                }
                            },
                            onRequestDeleteKeywordRule = { ruleId ->
                                if (isSmartSortingManagedExternally) {
                                    smartSortingEditorActions.onRequestDeleteKeywordRule(ruleId)
                                } else {
                                    smartSortingLocalModalState.pendingDeleteKeywordRuleId = ruleId
                                }
                            },
                            onOpenCreateKeywordRule = {
                                if (isSmartSortingManagedExternally) {
                                    smartSortingEditorActions.onOpenCreateKeywordRule()
                                } else {
                                    smartSortingLocalModalState.editingKeywordRuleId = null
                                    smartSortingLocalModalState.showKeywordRuleEditor = true
                                }
                            },
                            onEditFolder = { folder ->
                                when {
                                    isSmartSortingManagedExternally ->
                                        smartSortingEditorActions.onOpenEditFolder(folder)
                                    isFolderEditorManagedExternally ->
                                        onOpenEditCustomFolderDialog?.invoke(folder)
                                    else -> smartSortingLocalModalState.renamingFolderId = folder.folderId
                                }
                            },
                            onRequestDeleteFolder = { folderId ->
                                if (isSmartSortingManagedExternally) {
                                    smartSortingEditorActions.onRequestDeleteFolder(folderId)
                                } else {
                                    smartSortingLocalModalState.pendingDeleteFolderId = folderId
                                }
                            },
                            onOpenCreateFolder = {
                                when {
                                    isSmartSortingManagedExternally ->
                                        smartSortingEditorActions.onOpenCreateFolder()
                                    isFolderEditorManagedExternally ->
                                        onOpenCreateCustomFolderDialog?.invoke()
                                    else -> smartSortingLocalModalState.showCreateFolderDialog = true
                                }
                            },
                            onResortAllMessages = onResortAllMessages,
                        )
                    }

                    SettingsSubScreen.REPEAT_UNREAD_ALERTS -> {
                        item(
                            key = "subscreen_repeat_unread_alerts",
                            contentType = SettingsListContentType.SUBSCREEN_DETAIL_CARD,
                        ) {
                            SettingsCardSurface(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    SettingsRepeatUnreadAlertsSection(
                                        selectedIntervalMinutes = uiState.repeatUnreadIntervalMinutes,
                                        selectedMaxCount = uiState.repeatUnreadMaxCount,
                                        onSelectIntervalMinutes = onSelectRepeatUnreadIntervalMinutes,
                                        onSelectMaxCount = onSelectRepeatUnreadMaxCount,
                                        showTitle = false,
                                    )
                                }
                            }
                        }
                    }

                    SettingsSubScreen.NOTIFICATION_ACTION_BUTTONS -> {
                        item(
                            key = "subscreen_notification_action_buttons",
                            contentType = SettingsListContentType.SUBSCREEN_DETAIL_CARD,
                        ) {
                            SettingsCardSurface(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    SettingsNotificationActionSlotsSection(
                                        config = uiState.notificationActionSlots,
                                        previewPrivacyMode = uiState.notificationPreviewPrivacyMode,
                                        onSelectSlotAction = onSelectNotificationActionSlot,
                                        onSelectShadeMuteDuration = onSelectNotificationShadeMuteDuration,
                                        onSelectShadeSnoozeDuration = onSelectNotificationShadeSnoozeDuration,
                                        onResetToDefaults = onResetNotificationActionSlots,
                                        showTitle = false,
                                    )
                                }
                            }
                        }
                    }

                    SettingsSubScreen.QUIET_HOURS -> {
                        item(
                            key = "subscreen_quiet_hours",
                            contentType = SettingsListContentType.SUBSCREEN_DETAIL_CARD,
                        ) {
                            SettingsCardSurface(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    SettingsQuietHoursSection(
                                        config = uiState.quietHoursConfig,
                                        onUpdateConfig = onUpdateQuietHours,
                                        showTitle = false,
                                    )
                                }
                            }
                        }
                    }

                    SettingsSubScreen.PER_SIM_NOTIFICATION_CHANNELS -> {
                        item(
                            key = "subscreen_per_sim_notification_channels",
                            contentType = SettingsListContentType.SUBSCREEN_DETAIL_CARD,
                        ) {
                            SettingsCardSurface(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    SettingsPerSimNotificationChannelsSection(
                                        enabled = uiState.perSimNotificationChannelsEnabled,
                                        simChannels = uiState.simNotificationChannels,
                                        onToggleEnabled = onTogglePerSimNotificationChannels,
                                        onOpenChannelSettings = onOpenChannelSettings,
                                        showTitle = false,
                                    )
                                }
                            }
                        }
                    }

                    SettingsSubScreen.PROMO_OPT_OUTS -> {
                        promoOptOutsSubScreenItems(
                            records = uiState.promoOptOutRecords,
                            errorMessage = uiState.promoOptOutErrorMessage,
                            onReenableSender = onClearPromoOptOut,
                        )
                    }
                }
            }
        }
    }

    if (currentSubScreen == SettingsSubScreen.SMART_SORTING_RULES) {
        SmartSortingEditorModals(
            savedMoveRules = uiState.savedMoveRules,
            savedKeywordRules = uiState.savedKeywordRules,
            customFolders = uiState.customFolders,
            localModalState = smartSortingLocalModalState,
            onDeleteMoveRule = onDeleteMoveRule,
            onDeleteCustomFolder = onDeleteCustomFolder,
            onRenameCustomFolder = onRenameCustomFolder,
            onCreateCustomFolder = onCreateCustomFolder,
            onCreateCustomFolderWithStyle = onCreateCustomFolderWithStyle,
            onUpdateCustomFolder = onUpdateCustomFolder,
            onUpdateMoveRule = onUpdateMoveRule,
            onSaveKeywordRule = onSaveKeywordRule,
            onDeleteKeywordRule = onDeleteKeywordRule,
            customFolderEditorState = uiState.customFolderEditor,
            onOpenCreateCustomFolderDialog = onOpenCreateCustomFolderDialog,
            onOpenEditCustomFolderDialog = onOpenEditCustomFolderDialog,
            onDismissCustomFolderDialog = onDismissCustomFolderDialog,
            onClearCustomFolderEditorError = onClearCustomFolderEditorError,
            smartSortingEditorState =
                uiState.smartSortingEditorState.takeIf { smartSortingEditorActions != null },
            smartSortingEditorActions = smartSortingEditorActions,
        )
    }

    uiState.pendingSettingsRulesImport?.let { prepared ->
        SettingsAndRulesImportPreviewSheet(
            preview = prepared.preview,
            isApplying = uiState.isSettingsRulesTransferInProgress,
            onConfirm = onConfirmSettingsAndRulesImport,
            onDismiss = onDismissSettingsAndRulesImport,
            applyError = uiState.settingsRulesImportApplyError,
        )
    }

    if (showDiscardSmsSignatureDialog) {
        RuleEditorDiscardDialog(
            onConfirmDiscard = {
                showDiscardSmsSignatureDialog = false
                navigateBackSubScreen()
            },
            onKeepEditing = { showDiscardSmsSignatureDialog = false },
            dialogTestTag = SettingsWaveAj1TestTags.SMS_SIGNATURE_DISCARD_DIALOG,
            confirmTestTag = SettingsWaveAj1TestTags.SMS_SIGNATURE_DISCARD_CONFIRM_BUTTON,
            dismissTestTag = SettingsWaveAj1TestTags.SMS_SIGNATURE_DISCARD_KEEP_BUTTON,
        )
    }

    if (showDiscardAwayModeDialog) {
        RuleEditorDiscardDialog(
            onConfirmDiscard = {
                showDiscardAwayModeDialog = false
                navigateBackSubScreen()
            },
            onKeepEditing = { showDiscardAwayModeDialog = false },
            dialogTestTag = AwayModeTestTags.BACK_DISCARD_DIALOG,
            confirmTestTag = AwayModeTestTags.BACK_DISCARD_CONFIRM_BUTTON,
            dismissTestTag = AwayModeTestTags.BACK_DISCARD_KEEP_BUTTON,
        )
    }

    if (uiState.awayModeMultiNumberChoices.isNotEmpty()) {
        MultiNumberContactPickerDialog(
            items = uiState.awayModeMultiNumberChoices,
            contactDisplayName = uiState.awayModeMultiNumberChoices.first().displayName,
            fallbackTitle = stringResource(R.string.settings_auto_reply_choose_phone_number_title),
            cancelLabel = stringResource(R.string.settings_dialog_cancel),
            primaryText = { it.phoneNumber },
            secondaryText = { it.phoneTypeLabel },
            onSelect = onSelectAwayModeMultiNumberContact,
            onDismiss = onDismissAwayModeMultiNumberContactDialog,
            dialogTestTag = AwayModeTestTags.MULTI_NUMBER_PICKER_DIALOG,
            optionTestTagPrefix = AwayModeTestTags.MULTI_NUMBER_PICKER_OPTION_PREFIX,
        )
    }

    if (uiState.smsParserTester.isOpen && smsParserTesterActions != null) {
        SettingsSmsParserTesterSheet(
            state = uiState.smsParserTester,
            isFinanceLocked = uiState.isFinanceLockedForParserTester,
            recentLocalSms = uiState.recentLocalSmsForParserTester,
            onLoadRecentLocalSms = smsParserTesterActions.onLoadRecentLocalSms,
            onSelectRecentSms = smsParserTesterActions.onSelectRecentSms,
            onSenderChange = smsParserTesterActions.onSenderChange,
            onBodyChange = smsParserTesterActions.onBodyChange,
            onRunDiagnosis = smsParserTesterActions.onRunDiagnosis,
            onToggleAmountIndex = smsParserTesterActions.onToggleAmountIndex,
            onOpenInlineRuleForm = smsParserTesterActions.onOpenInlineRuleForm,
            onDebitKeywordsChange = smsParserTesterActions.onDebitKeywordsChange,
            onCreditKeywordsChange = smsParserTesterActions.onCreditKeywordsChange,
            onSaveCustomRule = smsParserTesterActions.onSaveCustomRule,
            onDismiss = smsParserTesterActions.onDismiss,
        )
    }
}

@Composable
internal fun SettingsRestrictedUnlockChecklistCard(
    uiState: SettingsUiState,
    onToggleOemGuide: () -> Unit,
    onSelectOemSkin: (OemSkin) -> Unit,
    onOpenAppInfoClick: () -> Unit,
    onRetryRolePromptClick: () -> Unit,
) {
    SettingsCardSurface(
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            RestrictedSettingsUnlockChecklistContent(
                appName = uiState.appName,
                phase = uiState.unlockPhase,
                selectedOemSkin = uiState.selectedOemSkin,
                isOemGuideExpanded = uiState.isOemGuideExpanded,
                statusAnnouncement = uiState.restrictedUnlockStatusMessage,
                onToggleOemGuide = onToggleOemGuide,
                onSelectOemSkin = onSelectOemSkin,
            )

            PrivateSmsPrimaryButton(
                onClick = onOpenAppInfoClick,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_OPEN_APP_INFO_BUTTON),
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_restricted_open_app_info_cta),
                    style = MaterialTheme.typography.labelLarge,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }

            TextButton(
                onClick = onRetryRolePromptClick,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_RETRY_ROLE_BUTTON),
                shape = CircleShape,
            ) {
                Text(
                    text = stringResource(R.string.settings_restricted_retry_cta),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
internal fun SettingsUnifiedDiagnosticsCard(
    uiState: SettingsUiState,
    onCopyDiagnosticsClick: () -> Unit,
    onExportDiagnosticsFileClick: () -> Unit,
    onShareDiagnosticsClick: () -> Unit,
    onRefreshSystemHealthClick: () -> Unit = {},
    onRestoreDefaultSmsClick: () -> Unit = {},
    onOpenAppNotificationSettings: () -> Unit = {},
    onOpenChannelSettings: (String) -> Unit = {},
    onOpenBatteryOptimizationSettingsClick: () -> Unit = {},
    onOpenExactAlarmSettingsClick: () -> Unit = {},
    onRequestContactsPermissionClick: () -> Unit = {},
    onOpenContactsAppInfoClick: () -> Unit = {},
    onOpenBackupClick: (() -> Unit)? = null,
    onOpenSmsParserTesterClick: (() -> Unit)? = null,
) {
    SettingsCardSurface(
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SettingsSystemHealthChecklistSection(
                checklist = uiState.systemHealthChecklist,
                appName = uiState.appName,
                selectedOemSkin = uiState.selectedOemSkin,
                onRefreshClick = onRefreshSystemHealthClick,
                onRestoreDefaultSmsClick = onRestoreDefaultSmsClick,
                onOpenAppNotificationSettings = onOpenAppNotificationSettings,
                onOpenChannelSettings = onOpenChannelSettings,
                onOpenBatteryOptimizationSettingsClick = onOpenBatteryOptimizationSettingsClick,
                onOpenExactAlarmSettingsClick = onOpenExactAlarmSettingsClick,
                onRequestContactsPermissionClick = onRequestContactsPermissionClick,
                onOpenContactsAppInfoClick = onOpenContactsAppInfoClick,
                onOpenBackupClick = onOpenBackupClick,
                onOpenSmsParserTesterClick = onOpenSmsParserTesterClick,
            )
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 6.dp),
                color = MaterialTheme.colorScheme.outlineVariant,
            )
            Text(
                text = stringResource(R.string.settings_summary_title),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            val versionDisplay =
                uiState.appVersionLabel.ifBlank {
                    stringResource(R.string.settings_summary_version_unknown)
                }
            Text(
                text = stringResource(R.string.settings_summary_version_format, versionDisplay),
                modifier = Modifier.testTag(SettingsTestTags.SETTINGS_APP_VERSION_SUMMARY),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.settings_summary_package_format, uiState.packageName),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val installSourceLabel =
                when (uiState.installSource.sourceKind) {
                    PackageSourceKind.STORE -> stringResource(R.string.settings_install_source_store)
                    PackageSourceKind.DOWNLOADED_FILE -> stringResource(R.string.settings_install_source_downloaded)
                    PackageSourceKind.LOCAL_FILE -> stringResource(R.string.settings_install_source_local)
                    PackageSourceKind.LEGACY_PRE_API_33 -> stringResource(R.string.settings_install_source_legacy)
                    PackageSourceKind.OTHER -> stringResource(R.string.settings_install_source_other)
                    PackageSourceKind.UNSPECIFIED -> stringResource(R.string.settings_install_source_unspecified)
                    PackageSourceKind.UNKNOWN -> stringResource(R.string.settings_install_source_unknown)
                }
            Text(
                text =
                    stringResource(
                        R.string.settings_summary_install_source_format,
                        installSourceLabel,
                        uiState.installSource.sdkInt,
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val notificationsStatusLabel =
                if (uiState.isNotificationsGranted) {
                    stringResource(R.string.settings_notifications_permission_granted)
                } else {
                    stringResource(R.string.settings_notifications_permission_not_granted)
                }
            Text(
                text = stringResource(R.string.settings_summary_notifications_format, notificationsStatusLabel),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val contactsStatusLabel =
                if (uiState.isContactsGranted) {
                    stringResource(R.string.settings_notifications_permission_granted)
                } else {
                    stringResource(R.string.settings_notifications_permission_not_granted)
                }
            Text(
                text = stringResource(R.string.settings_summary_contacts_format, contactsStatusLabel),
                modifier = Modifier.testTag(SettingsTestTags.SETTINGS_CONTACTS_PERMISSION_SUMMARY),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val networkAccessSummary =
                when (uiState.distributionFlavor) {
                    DistributionFlavor.OFFLINE ->
                        stringResource(R.string.settings_summary_network_access_offline)
                    DistributionFlavor.STANDARD ->
                        stringResource(R.string.settings_summary_network_access_standard)
                }
            Text(
                text = networkAccessSummary,
                modifier = Modifier.testTag(SettingsTestTags.SETTINGS_NETWORK_ACCESS_SUMMARY),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = onCopyDiagnosticsClick,
                modifier =
                    Modifier
                        .padding(top = 6.dp)
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_COPY_DIAGNOSTICS_BUTTON),
                shape = CircleShape,
            ) {
                Text(
                    text = stringResource(R.string.settings_summary_copy_diagnostics_cta),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            OutlinedButton(
                onClick = onExportDiagnosticsFileClick,
                modifier =
                    Modifier
                        .padding(top = 4.dp)
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsWaveU2TestTags.EXPORT_DIAGNOSTICS_FILE_BUTTON),
                shape = CircleShape,
            ) {
                Text(
                    text = stringResource(R.string.settings_export_diagnostics_file_cta),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            OutlinedButton(
                onClick = onShareDiagnosticsClick,
                modifier =
                    Modifier
                        .padding(top = 4.dp)
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_HELP_SHARE_DIAGNOSTICS_BUTTON),
                shape = CircleShape,
            ) {
                Text(
                    text = stringResource(R.string.settings_help_share_diagnostics_cta),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
internal fun SettingsAppearanceCard(
    selectedPreference: ThemePreference,
    selectedChatFontSize: ChatFontSizeOption,
    dynamicColor: Boolean,
    showDynamicColorToggle: Boolean,
    onSelectThemePreference: (ThemePreference) -> Unit,
    onSelectChatFontSize: (ChatFontSizeOption) -> Unit,
    onToggleDynamicColor: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val themeModeGroupCd = stringResource(R.string.settings_appearance_mode_group_cd)
    val chatFontSizeGroupCd = stringResource(R.string.settings_chat_font_size_group_cd)

    SettingsCardSurface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_APPEARANCE_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.settings_appearance_title),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.settings_appearance_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            AppearanceChatPreviewBox(
                selectedPreference = selectedPreference,
                selectedChatFontSize = selectedChatFontSize,
                dynamicColor = dynamicColor,
            )

            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup()
                        .semantics { contentDescription = themeModeGroupCd },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemePreference.entries.forEach { option ->
                    val label =
                        when (option) {
                            ThemePreference.SYSTEM -> stringResource(R.string.settings_appearance_mode_system)
                            ThemePreference.LIGHT -> stringResource(R.string.settings_appearance_mode_light)
                            ThemePreference.DARK -> stringResource(R.string.settings_appearance_mode_dark)
                            ThemePreference.AMOLED -> stringResource(R.string.settings_appearance_mode_amoled)
                        }
                    SettingsSelectablePill(
                        label = label,
                        selected = option == selectedPreference,
                        onClick = { onSelectThemePreference(option) },
                        testTag = SettingsTestTags.themeOption(option),
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.settings_chat_font_size_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.settings_chat_font_size_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .selectableGroup()
                            .semantics { contentDescription = chatFontSizeGroupCd },
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ChatFontSizeOption.entries.forEach { option ->
                        SettingsSelectablePill(
                            label = option.localizedLabel(),
                            selected = option == selectedChatFontSize,
                            onClick = { onSelectChatFontSize(option) },
                            testTag = SettingsTestTags.chatFontSizeOption(option),
                        )
                    }
                }
            }

            if (showDynamicColorToggle) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsToggleRow(
                    title = stringResource(R.string.settings_dynamic_color_title),
                    subtitle = stringResource(R.string.settings_dynamic_color_subtitle),
                    checked = dynamicColor,
                    onCheckedChange = onToggleDynamicColor,
                    modifier = Modifier.testTag(SettingsTestTags.SETTINGS_DYNAMIC_COLOR_SWITCH),
                )
            }
        }
    }
}

@Composable
internal fun AppearanceChatPreviewBox(
    selectedPreference: ThemePreference,
    selectedChatFontSize: ChatFontSizeOption,
    dynamicColor: Boolean,
    modifier: Modifier = Modifier,
) {
    val themeLabel =
        when (selectedPreference) {
            ThemePreference.SYSTEM -> stringResource(R.string.settings_appearance_mode_system)
            ThemePreference.LIGHT -> stringResource(R.string.settings_appearance_mode_light)
            ThemePreference.DARK -> stringResource(R.string.settings_appearance_mode_dark)
            ThemePreference.AMOLED -> stringResource(R.string.settings_appearance_mode_amoled)
        }
    val fontSizeLabel = selectedChatFontSize.localizedLabel()
    val previewCd =
        if (dynamicColor) {
            stringResource(
                R.string.settings_appearance_preview_dynamic_cd_format,
                themeLabel,
                fontSizeLabel,
            )
        } else {
            stringResource(
                R.string.settings_appearance_preview_cd_format,
                themeLabel,
                fontSizeLabel,
            )
        }

    MySmsTheme(
        themePreference = selectedPreference,
        dynamicColor = dynamicColor,
    ) {
        val colorScheme = MaterialTheme.colorScheme
        val extendedColors = LocalPrivateSmsExtendedColors.current
        val scaleFactor = selectedChatFontSize.scaleFactor
        val baseBodyStyle = MaterialTheme.typography.bodyMedium
        val scaledBodyStyle =
            baseBodyStyle.copy(
                fontSize = baseBodyStyle.fontSize * scaleFactor,
                lineHeight = baseBodyStyle.lineHeight * scaleFactor,
            )
        val baseTimeStyle = MaterialTheme.typography.labelSmall
        val scaledTimeStyle =
            baseTimeStyle.copy(
                fontSize = baseTimeStyle.fontSize * scaleFactor,
                lineHeight = baseTimeStyle.lineHeight * scaleFactor,
            )
        val incomingBubbleShape =
            MaterialTheme.shapes.large.copy(
                topStart = MaterialTheme.shapes.extraSmall.topStart,
            )
        val outgoingBubbleShape =
            MaterialTheme.shapes.large.copy(
                topEnd = MaterialTheme.shapes.extraSmall.topEnd,
            )

        Surface(
            modifier =
                modifier
                    .fillMaxWidth()
                    .testTag(SettingsTestTags.SETTINGS_APPEARANCE_CHAT_PREVIEW)
                    .clearAndSetSemantics {
                        contentDescription = previewCd
                    },
            shape = MaterialTheme.shapes.large,
            color = colorScheme.background,
            border = BorderStroke(1.dp, extendedColors.cardBorder),
        ) {
            BoxWithConstraints(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
            ) {
                val bubbleMaxWidth = minOf(maxWidth * 0.85f, 260.dp)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Surface(
                            modifier =
                                Modifier
                                    .widthIn(max = bubbleMaxWidth)
                                    .testTag(SettingsTestTags.SETTINGS_APPEARANCE_PREVIEW_INCOMING_BUBBLE),
                            shape = incomingBubbleShape,
                            color = colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, extendedColors.controlBorder),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_appearance_preview_incoming_message),
                                    modifier = Modifier.testTag(SettingsTestTags.SETTINGS_APPEARANCE_PREVIEW_INCOMING_TEXT),
                                    style = scaledBodyStyle,
                                    color = colorScheme.onSurface,
                                )
                                Text(
                                    text = stringResource(R.string.settings_appearance_preview_incoming_time),
                                    modifier = Modifier.testTag(SettingsTestTags.SETTINGS_APPEARANCE_PREVIEW_INCOMING_TIME),
                                    style = scaledTimeStyle,
                                    color = extendedColors.subtleText,
                                )
                            }
                        }
                    }

                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        Surface(
                            modifier =
                                Modifier
                                    .widthIn(max = bubbleMaxWidth)
                                    .testTag(SettingsTestTags.SETTINGS_APPEARANCE_PREVIEW_OUTGOING_BUBBLE),
                            shape = outgoingBubbleShape,
                            color = extendedColors.prominentContainer.container,
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalAlignment = Alignment.End,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_appearance_preview_outgoing_message),
                                    modifier = Modifier.testTag(SettingsTestTags.SETTINGS_APPEARANCE_PREVIEW_OUTGOING_TEXT),
                                    style = scaledBodyStyle,
                                    color = extendedColors.prominentContainer.content,
                                )
                                Text(
                                    text = stringResource(R.string.settings_appearance_preview_outgoing_time),
                                    modifier = Modifier.testTag(SettingsTestTags.SETTINGS_APPEARANCE_PREVIEW_OUTGOING_TIME),
                                    style = scaledTimeStyle,
                                    color = extendedColors.prominentContainer.content.copy(alpha = 0.85f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsDefaultSmsRoleCard(
    uiState: SettingsUiState,
    onRestoreDefaultSmsClick: () -> Unit,
) {
    val showRestoreAction = !uiState.isSmsRoleHeld && !uiState.showRestrictedUnlockGuide
    AccessibleStatusBanner(
        title =
            if (uiState.isSmsRoleHeld) {
                stringResource(R.string.settings_default_sms_active_title)
            } else {
                stringResource(R.string.settings_default_sms_inactive_title)
            },
        message =
            if (uiState.isSmsRoleHeld) {
                stringResource(R.string.settings_default_sms_active_body, uiState.appName)
            } else {
                stringResource(R.string.settings_default_sms_inactive_body, uiState.appName)
            },
        severity =
            if (uiState.isSmsRoleHeld) {
                AccessibleStatusBannerSeverity.Info
            } else {
                AccessibleStatusBannerSeverity.Warning
            },
        leadingIcon =
            if (uiState.isSmsRoleHeld) {
                Icons.Filled.CheckCircle
            } else {
                Icons.Filled.WarningAmber
            },
        containerColor =
            if (uiState.isSmsRoleHeld) {
                MaterialTheme.colorScheme.surfaceContainerLow
            } else {
                MaterialTheme.colorScheme.errorContainer
            },
        contentColor =
            if (uiState.isSmsRoleHeld) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onErrorContainer
            },
        iconTint =
            if (uiState.isSmsRoleHeld) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onErrorContainer
            },
        shape = MaterialTheme.shapes.large,
        border =
            if (uiState.isSmsRoleHeld) {
                BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.cardBorder)
            } else {
                null
            },
        modifier = Modifier.testTag(SettingsTestTags.SETTINGS_DEFAULT_SMS_ROLE_CARD),
        actionsContent =
            if (showRestoreAction) {
                {
                    PrivateSmsPrimaryButton(
                        onClick = onRestoreDefaultSmsClick,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(SettingsTestTags.SETTINGS_RESTORE_ROLE_BUTTON),
                        shape = CircleShape,
                    ) {
                        Text(
                            text = stringResource(R.string.settings_default_sms_restore_cta),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            } else {
                null
            },
    )
}

internal fun resolveAppVersionLabel(context: Context): String =
    runCatching {
        val packageManager = context.packageManager
        val packageInfo =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0L),
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(context.packageName, 0)
            }
        val versionName = packageInfo.versionName?.trim().orEmpty()
        val versionCode = PackageInfoCompat.getLongVersionCode(packageInfo)
        when {
            versionName.isNotEmpty() -> "$versionName ($versionCode)"
            versionCode > 0L -> "($versionCode)"
            else -> ""
        }
    }.getOrDefault("")

internal fun copyDiagnosticsToClipboard(
    context: Context,
    report: String,
): ClipboardCopyResult =
    SensitiveClipboardCopier.copyTextWithResult(
        context = context,
        label = context.getString(R.string.settings_diagnostics_clip_label),
        text = report,
        isSensitive = false,
    )

private fun shareDiagnosticsReport(
    context: Context,
    report: String,
): Boolean =
    runCatching {
        val sendIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.settings_diagnostics_share_subject))
                putExtra(Intent.EXTRA_TEXT, report)
            }
        val chooser =
            Intent
                .createChooser(
                    sendIntent,
                    context.getString(R.string.settings_diagnostics_share_chooser_title),
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
        context.startActivity(chooser)
        true
    }.getOrDefault(false)
