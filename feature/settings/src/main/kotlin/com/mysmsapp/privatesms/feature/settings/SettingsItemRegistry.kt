package com.mysmsapp.privatesms.feature.settings

import androidx.annotation.StringRes
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

internal object SettingsItemKeys {
    // Appearance & Inbox
    const val MSG_APPEARANCE = "msg_appearance"
    const val MSG_SWIPE_GESTURES = "msg_swipe_gestures"
    const val MSG_CONVERSATION_GESTURES = "msg_conversation_gestures"
    const val MSG_DEFAULT_TAB = "msg_default_tab"
    const val MSG_INBOX_EXPERIENCE = "msg_inbox_experience"

    // Messaging & SIM
    const val MSG_DEFAULT_SMS = "msg_default_sms"
    const val MSG_RESTRICTED_UNLOCK = "msg_restricted_unlock"
    const val MSG_DELIVERY_REPORTS = "msg_delivery_reports"
    const val MSG_SIMPLE_CHARACTERS = "msg_simple_characters"
    const val MSG_LONG_SMS_TO_MMS = "msg_long_sms_to_mms"
    const val MSG_SMS_SEND_DELAY = "msg_sms_send_delay"
    const val MSG_ENTER_KEY_SENDS = "msg_enter_key_sends"
    const val MSG_ASK_SIM_EVERY_TIME = "msg_ask_sim_every_time"
    const val MSG_MMS_AUTO_DOWNLOAD = "msg_mms_auto_download"
    const val MSG_DRILLDOWN_SMS_SIGNATURES = "msg_drilldown_sms_signatures"
    const val MSG_DRILLDOWN_QUICK_REPLIES = "msg_drilldown_quick_replies"
    const val MSG_DRILLDOWN_AUTO_REPLY = "msg_drilldown_auto_reply"

    // Notifications & Privacy
    const val NP_NOTIFICATIONS = "np_notifications"
    const val NP_NOTIFICATION_PREVIEW_PRIVACY = "np_notification_preview_privacy"
    const val NP_DRILLDOWN_REPEAT_UNREAD_ALERTS = "np_drilldown_repeat_unread_alerts"
    const val NP_DRILLDOWN_NOTIFICATION_ACTION_BUTTONS = "np_drilldown_notification_action_buttons"
    const val NP_DRILLDOWN_QUIET_HOURS = "np_drilldown_quiet_hours"
    const val NP_DRILLDOWN_PER_SIM_NOTIFICATION_CHANNELS = "np_drilldown_per_sim_notification_channels"
    const val NP_DRILLDOWN_PROMO_OPT_OUTS = "np_drilldown_promo_opt_outs"
    const val NP_BATTERY_EXEMPTION = "np_battery_exemption"
    const val NP_CONTACTS = "np_contacts"
    const val NP_ROOT_WARNING = "np_root_warning"
    const val NP_FLAG_SECURE = "np_flag_secure"
    const val NP_INCOGNITO_KEYBOARD = "np_incognito_keyboard"
    const val NP_OTP_CLIPBOARD = "np_otp_clipboard"
    const val NP_APP_LOCK = "np_app_lock"
    const val NP_APP_ICON_DISGUISE = "np_app_icon_disguise"
    const val NP_VAULT_BIN = "np_vault_bin"
    const val NP_SPAM_AND_BLOCKED = "np_spam_and_blocked"

    // Backup & Storage
    const val BS_BACKUP_RESTORE = "bs_backup_restore"
    const val BS_EXPORT_SETTINGS_RULES = "bs_export_settings_rules"
    const val BS_IMPORT_SETTINGS_RULES = "bs_import_settings_rules"
    const val BS_DRILLDOWN_AUTO_DELETE = "bs_drilldown_auto_delete"
    const val BS_DRILLDOWN_SMART_SORTING = "bs_drilldown_smart_sorting"

    // Advanced & Maintenance
    const val ADVANCED_DB_ENCRYPTION = "advanced_db_encryption"
    const val ADVANCED_DATA_MANAGEMENT = "advanced_data_management"
    const val ADVANCED_DANGER_ZONE = "advanced_danger_zone"

    // About & Support
    const val ABOUT_LEGAL = "about_legal"
    const val ABOUT_DIAGNOSTICS = "about_diagnostics"
    const val ABOUT_HELP_SUPPORT = "about_help_support"
}

internal data class SettingsCallbackAvailability(
    val hasAppLock: Boolean = false,
    val hasAppIconDisguise: Boolean = false,
    val hasVaultAndBin: Boolean = false,
    val hasSpamAndBlocked: Boolean = false,
    val hasBackup: Boolean = false,
    val hasSettingsAndRulesTransfer: Boolean = false,
)

internal enum class SettingsDirectAction {
    APP_LOCK,
    APP_ICON_DISGUISE,
    VAULT_AND_BIN,
    SPAM_AND_BLOCKED,
    BACKUP,
}

internal enum class SettingsSectionGroup(
    val headerKey: String,
    @StringRes val titleRes: Int,
) {
    APPEARANCE("header_appearance", R.string.settings_group_appearance),
    INBOX_ORGANIZATION("header_inbox_organization", R.string.settings_group_inbox_organization),
    CONVERSATIONS("header_conversations", R.string.settings_group_conversations),
    DEFAULT_SMS("header_default_sms", R.string.settings_group_default_sms),
    DELIVERY_ENCODING("header_delivery_encoding", R.string.settings_group_delivery_encoding),
    SIM_MMS("header_sim_mms", R.string.settings_group_sim_mms),
    COMPOSE_REPLIES("header_compose_replies", R.string.settings_group_compose_replies),
    ALERTS_CHANNELS("header_alerts_channels", R.string.settings_group_alerts_channels),
    ALERT_CONTROLS("header_alert_controls", R.string.settings_group_alert_controls),
    PROMOTIONAL_CONTROLS("header_promotional_controls", R.string.settings_group_promotional_controls),
    DELIVERY_RELIABILITY("header_delivery_reliability", R.string.settings_group_delivery_reliability),
    VAULT_SPAM_ACCESS("header_vault_spam_access", R.string.settings_group_vault_spam_access),
    DEVICE_HARDENING("header_device_hardening", R.string.settings_group_device_hardening),
    SECURITY_NOTICES("header_security_notices", R.string.settings_group_security_notices),
}

internal data class SettingsRegistryEntry(
    val itemKey: String,
    val searchKey: String,
    val hostSubScreen: SettingsSubScreen,
    val searchTargetSubScreen: SettingsSubScreen = hostSubScreen,
    val sectionGroup: SettingsSectionGroup? = null,
    @StringRes val titleRes: Int,
    val keywords: String,
    @StringRes val localizedSearchResIds: List<Int> = emptyList(),
    val directAction: SettingsDirectAction? = null,
    val isVisible: (SettingsUiState, SettingsCallbackAvailability) -> Boolean = { _, _ -> true },
) {
    val searchTargetItemKey: String?
        get() = if (directAction == null && searchTargetSubScreen == hostSubScreen) itemKey else null
}

internal object SettingsItemRegistry {
    val entries: List<SettingsRegistryEntry> =
        AppearanceInboxEntries +
            MessagingRoleAndCarrierEntries +
            MessagingSimAndMmsEntries +
            MessagingDrillDownEntries +
            NotificationsEntries +
            PrivacyDirectActionEntries +
            PrivacyHardeningAndNoticeEntries +
            BackupStorageEntries +
            AdvancedMaintenanceEntries +
            AboutSupportEntries

    fun visibleEntriesFor(
        subScreen: SettingsSubScreen,
        uiState: SettingsUiState,
        callbacks: SettingsCallbackAvailability = SettingsCallbackAvailability(),
    ): List<SettingsRegistryEntry> =
        entries.filter { entry ->
            entry.hostSubScreen == subScreen && entry.isVisible(uiState, callbacks)
        }

    fun itemKeysFor(
        subScreen: SettingsSubScreen,
        uiState: SettingsUiState,
        callbacks: SettingsCallbackAvailability = SettingsCallbackAvailability(),
    ): List<String> {
        val visible = visibleEntriesFor(subScreen, uiState, callbacks)
        val keys = mutableListOf<String>()
        var currentGroup: SettingsSectionGroup? = null
        for (entry in visible) {
            val group = entry.sectionGroup
            if (group != null && group != currentGroup) {
                keys.add(group.headerKey)
                currentGroup = group
            }
            keys.add(entry.itemKey)
        }
        return keys
    }

    fun matchingEntries(
        query: String,
        uiState: SettingsUiState,
        callbacks: SettingsCallbackAvailability,
        resolveString: (Int) -> String,
    ): List<SettingsRegistryEntry> =
        entries.filter { entry ->
            entry.isVisible(uiState, callbacks) &&
                matchesSettingsSearch(
                    query = query,
                    keywords = entry.keywords,
                    localizedFields =
                        entry.localizedSearchResIds
                            .map(resolveString)
                            .toTypedArray(),
                )
        }
}

private val AppearanceInboxEntries: List<SettingsRegistryEntry> =
    listOf(
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.MSG_APPEARANCE,
            searchKey = "appearance",
            hostSubScreen = SettingsSubScreen.APPEARANCE_INBOX,
            sectionGroup = SettingsSectionGroup.APPEARANCE,
            titleRes = R.string.settings_appearance_title,
            keywords = "appearance theme dark light amoled font text size dynamic color",
            localizedSearchResIds =
                listOf(
                    R.string.settings_appearance_title,
                    R.string.settings_appearance_subtitle,
                    R.string.settings_chat_font_size_title,
                    R.string.settings_chat_font_size_subtitle,
                    R.string.settings_dynamic_color_title,
                    R.string.settings_dynamic_color_subtitle,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.MSG_SWIPE_GESTURES,
            searchKey = "swipe_gestures",
            hostSubScreen = SettingsSubScreen.APPEARANCE_INBOX,
            sectionGroup = SettingsSectionGroup.INBOX_ORGANIZATION,
            titleRes = R.string.settings_swipe_gestures_title,
            keywords = "inbox swipe gestures left right archive pin delete",
            localizedSearchResIds =
                listOf(
                    R.string.settings_swipe_gestures_title,
                    R.string.settings_swipe_gestures_subtitle,
                    R.string.settings_swipe_left_title,
                    R.string.settings_swipe_right_title,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.MSG_DEFAULT_TAB,
            searchKey = "default_tab",
            hostSubScreen = SettingsSubScreen.APPEARANCE_INBOX,
            sectionGroup = SettingsSectionGroup.INBOX_ORGANIZATION,
            titleRes = R.string.settings_default_tab_title,
            keywords = "default inbox tab personal transactions promotions starred",
            localizedSearchResIds =
                listOf(
                    R.string.settings_default_tab_title,
                    R.string.settings_default_tab_subtitle,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.MSG_INBOX_EXPERIENCE,
            searchKey = "inbox_experience",
            hostSubScreen = SettingsSubScreen.APPEARANCE_INBOX,
            sectionGroup = SettingsSectionGroup.INBOX_ORGANIZATION,
            titleRes = R.string.settings_inbox_experience_title,
            keywords =
                "inbox conversations preview density lines compact balanced comfortable " +
                    "sort order newest oldest unread sender alphabetical " +
                    "iphone tapback reactions emoji unanswered nudges reply follow up " +
                    "keep chats archived archive unarchive stay archived",
            localizedSearchResIds =
                listOf(
                    R.string.settings_inbox_experience_title,
                    R.string.settings_inbox_experience_subtitle,
                    R.string.settings_inbox_preview_density_title,
                    R.string.settings_inbox_preview_density_subtitle,
                    R.string.settings_inbox_sort_mode_title,
                    R.string.settings_inbox_sort_mode_subtitle,
                    R.string.settings_iphone_reactions_title,
                    R.string.settings_iphone_reactions_subtitle,
                    R.string.settings_unanswered_nudges_title,
                    R.string.settings_unanswered_nudges_subtitle,
                    R.string.settings_keep_archived_chats_title,
                    R.string.settings_keep_archived_chats_subtitle,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.BS_DRILLDOWN_SMART_SORTING,
            searchKey = "smart_sorting",
            hostSubScreen = SettingsSubScreen.APPEARANCE_INBOX,
            searchTargetSubScreen = SettingsSubScreen.SMART_SORTING_RULES,
            sectionGroup = SettingsSectionGroup.INBOX_ORGANIZATION,
            titleRes = R.string.settings_smart_sorting_title,
            keywords = "smart sorting rules folders create custom folder keyword move",
            localizedSearchResIds =
                listOf(
                    R.string.settings_smart_sorting_title,
                    R.string.settings_smart_sorting_subtitle,
                    R.string.settings_smart_sorting_create_folder_cta,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.MSG_CONVERSATION_GESTURES,
            searchKey = "conversation_gestures",
            hostSubScreen = SettingsSubScreen.APPEARANCE_INBOX,
            sectionGroup = SettingsSectionGroup.CONVERSATIONS,
            titleRes = R.string.settings_conversation_gestures_title,
            keywords = "conversation gestures double tap message bubble star copy quick react reply",
            localizedSearchResIds =
                listOf(
                    R.string.settings_conversation_gestures_title,
                    R.string.settings_conversation_gestures_subtitle,
                    R.string.settings_double_tap_message_title,
                    R.string.settings_double_tap_quick_react_sms_note,
                ),
        ),
    )

private val MessagingRoleAndCarrierEntries: List<SettingsRegistryEntry> =
    listOf(
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.MSG_DEFAULT_SMS,
            searchKey = "default_sms",
            hostSubScreen = SettingsSubScreen.MESSAGING_SIM,
            sectionGroup = SettingsSectionGroup.DEFAULT_SMS,
            titleRes = R.string.settings_default_sms_active_title,
            keywords = "default sms app role restore restricted unlock",
            localizedSearchResIds =
                listOf(
                    R.string.settings_default_sms_active_title,
                    R.string.settings_default_sms_inactive_title,
                    R.string.settings_default_sms_restore_cta,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.MSG_RESTRICTED_UNLOCK,
            searchKey = "restricted_unlock",
            hostSubScreen = SettingsSubScreen.MESSAGING_SIM,
            sectionGroup = SettingsSectionGroup.DEFAULT_SMS,
            titleRes = R.string.settings_restricted_unlock_guide_title,
            keywords = "restricted unlock sideload app info allow restricted settings checklist",
            localizedSearchResIds =
                listOf(
                    R.string.settings_restricted_unlock_guide_title,
                    R.string.settings_restricted_open_app_info_cta,
                    R.string.settings_restricted_retry_cta,
                ),
            isVisible = { uiState, _ -> !uiState.isSmsRoleHeld && uiState.showRestrictedUnlockGuide },
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.MSG_DELIVERY_REPORTS,
            searchKey = "delivery_reports",
            hostSubScreen = SettingsSubScreen.MESSAGING_SIM,
            sectionGroup = SettingsSectionGroup.DELIVERY_ENCODING,
            titleRes = R.string.settings_delivery_reports_title,
            keywords = "sms delivery reports carrier status",
            localizedSearchResIds =
                listOf(
                    R.string.settings_delivery_reports_title,
                    R.string.settings_delivery_reports_subtitle,
                    R.string.settings_delivery_reports_switch_label,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.MSG_SIMPLE_CHARACTERS,
            searchKey = "simple_characters",
            hostSubScreen = SettingsSubScreen.MESSAGING_SIM,
            sectionGroup = SettingsSectionGroup.DELIVERY_ENCODING,
            titleRes = R.string.settings_simple_characters_title,
            keywords = "simple characters gsm transliteration unicode sms",
            localizedSearchResIds =
                listOf(
                    R.string.settings_simple_characters_title,
                    R.string.settings_simple_characters_subtitle,
                    R.string.settings_simple_characters_switch_label,
                ),
        ),
    )

private val MessagingSimAndMmsEntries: List<SettingsRegistryEntry> =
    listOf(
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.MSG_LONG_SMS_TO_MMS,
            searchKey = "long_sms_to_mms",
            hostSubScreen = SettingsSubScreen.MESSAGING_SIM,
            sectionGroup = SettingsSectionGroup.DELIVERY_ENCODING,
            titleRes = R.string.settings_long_sms_to_mms_title,
            keywords = "long text sms mms convert carrier limit always sms",
            localizedSearchResIds =
                listOf(
                    R.string.settings_long_sms_to_mms_title,
                    R.string.settings_long_sms_to_mms_subtitle,
                    R.string.settings_long_sms_to_mms_mode_carrier_default,
                    R.string.settings_long_sms_to_mms_mode_custom_threshold,
                    R.string.settings_long_sms_to_mms_mode_always_sms,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.MSG_SMS_SEND_DELAY,
            searchKey = "sms_send_delay",
            hostSubScreen = SettingsSubScreen.MESSAGING_SIM,
            sectionGroup = SettingsSectionGroup.DELIVERY_ENCODING,
            titleRes = R.string.settings_sms_send_delay_title,
            keywords = "delay before sending sms undo cancel timer seconds 3s 5s",
            localizedSearchResIds =
                listOf(
                    R.string.settings_sms_send_delay_title,
                    R.string.settings_sms_send_delay_subtitle,
                    R.string.settings_sms_send_delay_off,
                    R.string.settings_sms_send_delay_desc_off,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.MSG_ASK_SIM_EVERY_TIME,
            searchKey = "ask_sim_every_time",
            hostSubScreen = SettingsSubScreen.MESSAGING_SIM,
            sectionGroup = SettingsSectionGroup.SIM_MMS,
            titleRes = R.string.settings_ask_sim_every_time_title,
            keywords = "ask sim dual sim sim prompt ask every time choose sim before sending",
            localizedSearchResIds =
                listOf(
                    R.string.settings_ask_sim_every_time_title,
                    R.string.settings_ask_sim_every_time_subtitle,
                    R.string.settings_ask_sim_every_time_toggle_title,
                    R.string.settings_ask_sim_every_time_toggle_subtitle,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.MSG_MMS_AUTO_DOWNLOAD,
            searchKey = "mms_auto_download",
            hostSubScreen = SettingsSubScreen.MESSAGING_SIM,
            sectionGroup = SettingsSectionGroup.SIM_MMS,
            titleRes = R.string.settings_mms_card_title,
            keywords = "mms auto download roaming media group mass sms",
            localizedSearchResIds =
                listOf(
                    R.string.settings_mms_card_title,
                    R.string.settings_mms_card_subtitle,
                    R.string.settings_mms_auto_download_title,
                    R.string.settings_mms_auto_download_roaming_title,
                    R.string.settings_group_mms_default_title,
                ),
        ),
    )

private val MessagingDrillDownEntries: List<SettingsRegistryEntry> =
    listOf(
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.MSG_ENTER_KEY_SENDS,
            searchKey = "enter_key_sends",
            hostSubScreen = SettingsSubScreen.MESSAGING_SIM,
            sectionGroup = SettingsSectionGroup.COMPOSE_REPLIES,
            titleRes = R.string.settings_enter_key_sends_title,
            keywords = "enter key sends message return keyboard hardware send shift enter",
            localizedSearchResIds =
                listOf(
                    R.string.settings_enter_key_sends_title,
                    R.string.settings_enter_key_sends_subtitle,
                    R.string.settings_enter_key_sends_switch_label,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.MSG_DRILLDOWN_SMS_SIGNATURES,
            searchKey = "sms_signature",
            hostSubScreen = SettingsSubScreen.MESSAGING_SIM,
            searchTargetSubScreen = SettingsSubScreen.SMS_SIGNATURES,
            sectionGroup = SettingsSectionGroup.COMPOSE_REPLIES,
            titleRes = R.string.settings_sms_signature_title,
            keywords = "sms signature global sim",
            localizedSearchResIds =
                listOf(
                    R.string.settings_sms_signature_title,
                    R.string.settings_sms_signature_subtitle,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.MSG_DRILLDOWN_QUICK_REPLIES,
            searchKey = "quick_replies",
            hostSubScreen = SettingsSubScreen.MESSAGING_SIM,
            searchTargetSubScreen = SettingsSubScreen.QUICK_REPLIES,
            sectionGroup = SettingsSectionGroup.COMPOSE_REPLIES,
            titleRes = R.string.settings_quick_replies_title,
            keywords = "quick replies templates canned responses fast reply presets",
            localizedSearchResIds =
                listOf(
                    R.string.settings_quick_replies_title,
                    R.string.settings_quick_replies_subtitle,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.MSG_DRILLDOWN_AUTO_REPLY,
            searchKey = "auto_reply",
            hostSubScreen = SettingsSubScreen.MESSAGING_SIM,
            searchTargetSubScreen = SettingsSubScreen.AUTO_REPLY,
            sectionGroup = SettingsSectionGroup.COMPOSE_REPLIES,
            titleRes = R.string.settings_auto_reply_title,
            keywords = "auto reply away mode driving meeting vacation out of office roaming cooldown do not reply",
            localizedSearchResIds =
                listOf(
                    R.string.settings_auto_reply_title,
                    R.string.settings_auto_reply_subtitle,
                ),
        ),
    )

private val NotificationsEntries: List<SettingsRegistryEntry> =
    listOf(
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.NP_NOTIFICATIONS,
            searchKey = "notifications",
            hostSubScreen = SettingsSubScreen.NOTIFICATIONS,
            sectionGroup = SettingsSectionGroup.ALERTS_CHANNELS,
            titleRes = R.string.settings_notifications_title,
            keywords = "notifications alerts channels permissions",
            localizedSearchResIds =
                listOf(
                    R.string.settings_notifications_title,
                    R.string.settings_notifications_subtitle,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.NP_NOTIFICATION_PREVIEW_PRIVACY,
            searchKey = "notification_preview_privacy",
            hostSubScreen = SettingsSubScreen.NOTIFICATIONS,
            sectionGroup = SettingsSectionGroup.ALERTS_CHANNELS,
            titleRes = R.string.settings_notifications_preview_privacy_title,
            keywords = "preview sender only otp hide sensitive lock screen notifications",
            localizedSearchResIds =
                listOf(
                    R.string.settings_notifications_preview_privacy_title,
                    R.string.settings_notifications_preview_privacy_subtitle,
                    R.string.settings_notifications_preview_mode_sender_only_title,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.NP_DRILLDOWN_NOTIFICATION_ACTION_BUTTONS,
            searchKey = "notification_action_buttons",
            hostSubScreen = SettingsSubScreen.NOTIFICATIONS,
            searchTargetSubScreen = SettingsSubScreen.NOTIFICATION_ACTION_BUTTONS,
            sectionGroup = SettingsSectionGroup.ALERT_CONTROLS,
            titleRes = R.string.settings_notification_actions_title,
            keywords =
                "notification action buttons notification buttons quick actions shade actions " +
                    "reply mark as read archive delete block sender mute duration shade mute duration " +
                    "snooze duration shade snooze duration",
            localizedSearchResIds =
                listOf(
                    R.string.settings_notification_actions_title,
                    R.string.settings_notification_actions_subtitle,
                    R.string.settings_notification_actions_mute_duration_label,
                    R.string.settings_notification_actions_snooze_duration_label,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.NP_DRILLDOWN_QUIET_HOURS,
            searchKey = "quiet_hours",
            hostSubScreen = SettingsSubScreen.NOTIFICATIONS,
            searchTargetSubScreen = SettingsSubScreen.QUIET_HOURS,
            sectionGroup = SettingsSectionGroup.ALERT_CONTROLS,
            titleRes = R.string.settings_quiet_hours_title,
            keywords = "quiet hours dnd do not disturb mute schedule",
            localizedSearchResIds =
                listOf(
                    R.string.settings_quiet_hours_title,
                    R.string.settings_quiet_hours_subtitle,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.NP_DRILLDOWN_PER_SIM_NOTIFICATION_CHANNELS,
            searchKey = "per_sim_notification_channels",
            hostSubScreen = SettingsSubScreen.NOTIFICATIONS,
            searchTargetSubScreen = SettingsSubScreen.PER_SIM_NOTIFICATION_CHANNELS,
            sectionGroup = SettingsSectionGroup.ALERT_CONTROLS,
            titleRes = R.string.settings_notifications_per_sim_title,
            keywords = "per-sim per sim sim tone sim channels",
            localizedSearchResIds =
                listOf(
                    R.string.settings_notifications_per_sim_title,
                    R.string.settings_notifications_per_sim_subtitle,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.NP_DRILLDOWN_PROMO_OPT_OUTS,
            searchKey = "promo_opt_outs",
            hostSubScreen = SettingsSubScreen.NOTIFICATIONS,
            searchTargetSubScreen = SettingsSubScreen.PROMO_OPT_OUTS,
            sectionGroup = SettingsSectionGroup.PROMOTIONAL_CONTROLS,
            titleRes = R.string.settings_promo_opt_outs_title,
            keywords =
                "promotional promo opt out opted out unsubscribe stop mute muted senders " +
                    "re-enable marketing alerts offers",
            localizedSearchResIds =
                listOf(
                    R.string.settings_promo_opt_outs_title,
                    R.string.settings_promo_opt_outs_subtitle,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.NP_DRILLDOWN_REPEAT_UNREAD_ALERTS,
            searchKey = "repeat_unread_alerts",
            hostSubScreen = SettingsSubScreen.NOTIFICATIONS,
            searchTargetSubScreen = SettingsSubScreen.REPEAT_UNREAD_ALERTS,
            sectionGroup = SettingsSectionGroup.DELIVERY_RELIABILITY,
            titleRes = R.string.settings_repeat_unread_title,
            keywords = "repeat unread reminder alerts",
            localizedSearchResIds =
                listOf(
                    R.string.settings_repeat_unread_title,
                    R.string.settings_repeat_unread_subtitle,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.NP_BATTERY_EXEMPTION,
            searchKey = "battery_exemption",
            hostSubScreen = SettingsSubScreen.NOTIFICATIONS,
            sectionGroup = SettingsSectionGroup.DELIVERY_RELIABILITY,
            titleRes = R.string.settings_battery_exemption_title,
            keywords =
                "battery optimization exemption reliability background reminders " +
                    "scheduled sms oem xiaomi samsung oppo vivo unrestricted",
            localizedSearchResIds =
                listOf(
                    R.string.settings_battery_exemption_title,
                    R.string.settings_battery_exemption_subtitle,
                    R.string.settings_battery_oem_guide_header,
                    R.string.settings_battery_open_settings_cta,
                ),
        ),
    )

private val PrivacyDirectActionEntries: List<SettingsRegistryEntry> =
    listOf(
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.NP_VAULT_BIN,
            searchKey = "vault_and_bin",
            hostSubScreen = SettingsSubScreen.PRIVACY_SECURITY,
            sectionGroup = SettingsSectionGroup.VAULT_SPAM_ACCESS,
            titleRes = R.string.settings_vault_bin_card_title,
            keywords = "private vault recycle bin hidden trash",
            localizedSearchResIds =
                listOf(
                    R.string.settings_vault_bin_card_title,
                    R.string.settings_vault_bin_card_subtitle,
                ),
            directAction = SettingsDirectAction.VAULT_AND_BIN,
            isVisible = { _, callbacks -> callbacks.hasVaultAndBin },
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.NP_SPAM_AND_BLOCKED,
            searchKey = "spam_and_blocked",
            hostSubScreen = SettingsSubScreen.PRIVACY_SECURITY,
            sectionGroup = SettingsSectionGroup.VAULT_SPAM_ACCESS,
            titleRes = R.string.settings_spam_and_blocked_title,
            keywords = "spam blocked numbers sender blocklist quarantine export import keyword regex",
            localizedSearchResIds =
                listOf(
                    R.string.settings_spam_and_blocked_title,
                    R.string.settings_spam_and_blocked_subtitle,
                ),
            directAction = SettingsDirectAction.SPAM_AND_BLOCKED,
            isVisible = { _, callbacks -> callbacks.hasSpamAndBlocked },
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.NP_APP_LOCK,
            searchKey = "app_lock",
            hostSubScreen = SettingsSubScreen.PRIVACY_SECURITY,
            sectionGroup = SettingsSectionGroup.VAULT_SPAM_ACCESS,
            titleRes = R.string.settings_app_lock_title,
            keywords = "app lock pin biometric security",
            localizedSearchResIds =
                listOf(
                    R.string.settings_app_lock_title,
                    R.string.settings_app_lock_subtitle,
                ),
            directAction = SettingsDirectAction.APP_LOCK,
            isVisible = { _, callbacks -> callbacks.hasAppLock },
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.NP_APP_ICON_DISGUISE,
            searchKey = "app_icon_disguise",
            hostSubScreen = SettingsSubScreen.PRIVACY_SECURITY,
            sectionGroup = SettingsSectionGroup.VAULT_SPAM_ACCESS,
            titleRes = R.string.vault_icon_disguise_title,
            keywords = "app icon disguise launcher stealth hide icon calculator notes weather",
            localizedSearchResIds =
                listOf(
                    R.string.vault_icon_disguise_title,
                    R.string.vault_icon_disguise_subtitle,
                    DesignSystemR.string.launcher_icon_preset_default_format,
                    DesignSystemR.string.launcher_icon_preset_calculator,
                    DesignSystemR.string.launcher_icon_preset_notes,
                    DesignSystemR.string.launcher_icon_preset_weather,
                ),
            directAction = SettingsDirectAction.APP_ICON_DISGUISE,
            isVisible = { _, callbacks -> callbacks.hasAppIconDisguise },
        ),
    )

private val PrivacyHardeningAndNoticeEntries: List<SettingsRegistryEntry> =
    listOf(
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.NP_FLAG_SECURE,
            searchKey = "flag_secure",
            hostSubScreen = SettingsSubScreen.PRIVACY_SECURITY,
            sectionGroup = SettingsSectionGroup.DEVICE_HARDENING,
            titleRes = R.string.settings_whole_app_flag_secure_title,
            keywords = "block screenshots screen capture flag secure privacy",
            localizedSearchResIds =
                listOf(
                    R.string.settings_whole_app_flag_secure_title,
                    R.string.settings_whole_app_flag_secure_body,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.NP_OTP_CLIPBOARD,
            searchKey = "otp_clipboard",
            hostSubScreen = SettingsSubScreen.PRIVACY_SECURITY,
            sectionGroup = SettingsSectionGroup.DEVICE_HARDENING,
            titleRes = R.string.settings_otp_clipboard_title,
            keywords = "otp clipboard auto clear verification code",
            localizedSearchResIds =
                listOf(
                    R.string.settings_otp_clipboard_title,
                    R.string.settings_otp_clipboard_body,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.NP_INCOGNITO_KEYBOARD,
            searchKey = "incognito_keyboard",
            hostSubScreen = SettingsSubScreen.PRIVACY_SECURITY,
            sectionGroup = SettingsSectionGroup.DEVICE_HARDENING,
            titleRes = R.string.settings_incognito_keyboard_title,
            keywords = "incognito keyboard private typing ime personalized learning privacy",
            localizedSearchResIds =
                listOf(
                    R.string.settings_incognito_keyboard_title,
                    R.string.settings_incognito_keyboard_body,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.NP_ROOT_WARNING,
            searchKey = "root_warning",
            hostSubScreen = SettingsSubScreen.PRIVACY_SECURITY,
            sectionGroup = SettingsSectionGroup.SECURITY_NOTICES,
            titleRes = R.string.settings_root_warning_title,
            keywords = "root tamper security warning device",
            localizedSearchResIds = listOf(R.string.settings_root_warning_title),
            isVisible = { uiState, _ -> uiState.rootTamperStatus.isRiskDetected && !uiState.isRootWarningDismissed },
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.NP_CONTACTS,
            searchKey = "contacts",
            hostSubScreen = SettingsSubScreen.PRIVACY_SECURITY,
            sectionGroup = SettingsSectionGroup.SECURITY_NOTICES,
            titleRes = R.string.settings_contacts_title,
            keywords = "contacts permission names",
            localizedSearchResIds =
                listOf(
                    R.string.settings_contacts_title,
                    R.string.settings_contacts_subtitle,
                ),
            isVisible = { uiState, _ -> !uiState.isContactsGranted },
        ),
    )

private val BackupStorageEntries: List<SettingsRegistryEntry> =
    listOf(
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.BS_BACKUP_RESTORE,
            searchKey = "backup",
            hostSubScreen = SettingsSubScreen.BACKUP_STORAGE,
            titleRes = R.string.settings_backup_card_title,
            keywords = "encrypted backup restore export import",
            localizedSearchResIds =
                listOf(
                    R.string.settings_backup_card_title,
                    R.string.settings_backup_card_subtitle,
                ),
            directAction = SettingsDirectAction.BACKUP,
            isVisible = { _, callbacks -> callbacks.hasBackup },
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.BS_EXPORT_SETTINGS_RULES,
            searchKey = "export_settings_rules",
            hostSubScreen = SettingsSubScreen.BACKUP_STORAGE,
            titleRes = R.string.settings_export_settings_rules_title,
            keywords = "export settings rules json preferences folders blocklist portable backup",
            localizedSearchResIds =
                listOf(
                    R.string.settings_export_settings_rules_title,
                    R.string.settings_export_settings_rules_subtitle,
                ),
            isVisible = { _, callbacks -> callbacks.hasSettingsAndRulesTransfer },
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.BS_IMPORT_SETTINGS_RULES,
            searchKey = "import_settings_rules",
            hostSubScreen = SettingsSubScreen.BACKUP_STORAGE,
            titleRes = R.string.settings_import_settings_rules_title,
            keywords = "import settings rules json preferences folders blocklist merge restore",
            localizedSearchResIds =
                listOf(
                    R.string.settings_import_settings_rules_title,
                    R.string.settings_import_settings_rules_subtitle,
                ),
            isVisible = { _, callbacks -> callbacks.hasSettingsAndRulesTransfer },
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.BS_DRILLDOWN_AUTO_DELETE,
            searchKey = "auto_delete",
            hostSubScreen = SettingsSubScreen.BACKUP_STORAGE,
            searchTargetSubScreen = SettingsSubScreen.AUTO_DELETE_CLEANUP,
            titleRes = R.string.settings_auto_delete_title,
            keywords = "auto delete cleanup retention otp promotions spam",
            localizedSearchResIds =
                listOf(
                    R.string.settings_auto_delete_title,
                    R.string.settings_auto_delete_subtitle,
                ),
        ),
    )

private val AdvancedMaintenanceEntries: List<SettingsRegistryEntry> =
    listOf(
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.ADVANCED_DB_ENCRYPTION,
            searchKey = "db_encryption",
            hostSubScreen = SettingsSubScreen.ADVANCED_MAINTENANCE,
            titleRes = R.string.settings_db_encryption_title,
            keywords = "database encryption key rotation rekey sqlcipher recovery advanced",
            localizedSearchResIds =
                listOf(
                    R.string.settings_db_encryption_title,
                    R.string.settings_db_encryption_body,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.ADVANCED_DATA_MANAGEMENT,
            searchKey = "data_management",
            hostSubScreen = SettingsSubScreen.ADVANCED_MAINTENANCE,
            titleRes = R.string.settings_data_management_title,
            keywords = "data management maintenance storage vacuum integrity cache cleanup advanced",
            localizedSearchResIds =
                listOf(
                    R.string.settings_data_management_title,
                    R.string.settings_data_management_storage_header,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.ADVANCED_DANGER_ZONE,
            searchKey = "danger_zone",
            hostSubScreen = SettingsSubScreen.ADVANCED_MAINTENANCE,
            titleRes = R.string.settings_danger_zone_title,
            keywords = "danger zone erase wipe reset delete all app data advanced",
            localizedSearchResIds =
                listOf(
                    R.string.settings_danger_zone_title,
                    R.string.settings_danger_zone_body,
                    R.string.settings_erase_all_data_cta,
                ),
        ),
    )

private val AboutSupportEntries: List<SettingsRegistryEntry> =
    listOf(
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.ABOUT_LEGAL,
            searchKey = "about_legal",
            hostSubScreen = SettingsSubScreen.ABOUT_SUPPORT,
            titleRes = R.string.settings_about_legal_title,
            keywords = "about legal privacy policy licenses offline",
            localizedSearchResIds =
                listOf(
                    R.string.settings_about_legal_title,
                    R.string.settings_about_legal_subtitle,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.ABOUT_DIAGNOSTICS,
            searchKey = "install_summary",
            hostSubScreen = SettingsSubScreen.ABOUT_SUPPORT,
            titleRes = R.string.settings_summary_title,
            keywords =
                "install source diagnostics version package network access export " +
                    "system health checklist battery exact alarm notifications contacts backup",
            localizedSearchResIds =
                listOf(
                    R.string.settings_summary_title,
                    R.string.settings_health_title,
                    R.string.settings_health_subtitle,
                    R.string.settings_summary_copy_diagnostics_cta,
                    R.string.settings_export_diagnostics_file_cta,
                ),
        ),
        SettingsRegistryEntry(
            itemKey = SettingsItemKeys.ABOUT_HELP_SUPPORT,
            searchKey = "help_support",
            hostSubScreen = SettingsSubScreen.ABOUT_SUPPORT,
            titleRes = R.string.settings_help_title,
            keywords = "help support faq troubleshooting diagnostics",
            localizedSearchResIds =
                listOf(
                    R.string.settings_help_title,
                    R.string.settings_help_subtitle,
                ),
        ),
    )
