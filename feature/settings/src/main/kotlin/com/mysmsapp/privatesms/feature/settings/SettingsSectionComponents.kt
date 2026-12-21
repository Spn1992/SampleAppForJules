package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

@Composable
internal fun SettingsCardSurface(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, extended.cardBorder),
        content = content,
    )
}

private val WHITESPACE_REGEX = Regex("\\s+")

internal fun matchesSettingsSearch(
    query: String,
    keywords: String,
    vararg localizedFields: String,
): Boolean {
    val tokens =
        query
            .trim()
            .split(WHITESPACE_REGEX)
            .filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return true
    val searchableText =
        buildString {
            append(keywords)
            localizedFields.forEach { field ->
                if (field.isNotBlank()) {
                    append(' ')
                    append(field)
                }
            }
        }
    return tokens.all { token -> searchableText.contains(token, ignoreCase = true) }
}

@Composable
internal fun SettingsSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_SEARCH_INPUT),
        singleLine = true,
        label = { Text(stringResource(R.string.settings_search_label)) },
        placeholder = { Text(stringResource(R.string.settings_search_placeholder)) },
        leadingIcon = {
            Icon(
                imageVector = Icons.Filled.Search,
                contentDescription = null,
            )
        },
        trailingIcon =
            if (query.isNotEmpty()) {
                {
                    IconButton(
                        onClick = { onQueryChange("") },
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag(SettingsTestTags.SETTINGS_SEARCH_CLEAR_BUTTON),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.settings_search_clear_cd),
                        )
                    }
                }
            } else {
                null
            },
        shape = MaterialTheme.shapes.large,
    )
}

@Composable
internal fun SettingsCategoryHeading(
    title: String,
    testTag: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = title,
        modifier =
            modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                .testTag(testTag)
                .semantics { heading() },
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
internal fun SettingsCollapsibleAdvancedHeader(
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val stateDesc =
        if (expanded) {
            stringResource(R.string.settings_advanced_state_expanded)
        } else {
            stringResource(R.string.settings_advanced_state_collapsed)
        }

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.SETTINGS_ADVANCED_SECTION_TOGGLE)
                .semantics(mergeDescendants = true) {
                    stateDescription = stateDesc
                }.clickable(
                    role = Role.Button,
                    onClick = onToggle,
                ),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.cardBorder),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f).padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_section_advanced),
                    modifier =
                        Modifier
                            .testTag(SettingsTestTags.SETTINGS_SECTION_ADVANCED)
                            .semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.settings_advanced_toggle_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun SettingsSearchEmptyState(
    query: String,
    modifier: Modifier = Modifier,
) {
    SettingsCardSurface(
        modifier =
            modifier
                .testTag(SettingsTestTags.SETTINGS_SEARCH_EMPTY_STATE)
                .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Text(
            text = stringResource(R.string.settings_search_empty_state, query),
            modifier = Modifier.padding(16.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

internal data class SettingsSearchVisibility(
    val showAppearance: Boolean,
    val showDefaultSms: Boolean,
    val showSwipeGestures: Boolean,
    val showDefaultTab: Boolean,
    val showInboxExperience: Boolean,
    val showDeliveryReports: Boolean,
    val showSimpleCharacters: Boolean,
    val showLongSmsToMms: Boolean,
    val showSmsSendDelay: Boolean,
    val showMmsAutoDownload: Boolean,
    val showSmsSignature: Boolean,
    val showQuickReplies: Boolean,
    val showNotifications: Boolean,
    val showBatteryExemption: Boolean,
    val showContacts: Boolean,
    val showRootWarning: Boolean,
    val showFlagSecure: Boolean,
    val showOtpClipboard: Boolean,
    val showAppLock: Boolean,
    val showVaultAndBin: Boolean,
    val showSpamAndBlocked: Boolean,
    val showBackup: Boolean,
    val showAutoDelete: Boolean,
    val showSmartSorting: Boolean,
    val showDbEncryption: Boolean,
    val showDataManagement: Boolean,
    val showAboutLegal: Boolean,
    val showInstallSummary: Boolean,
    val showHelpSupport: Boolean,
) {
    val showMessagingSection: Boolean
        get() =
            showAppearance ||
                showDefaultSms ||
                showSwipeGestures ||
                showDefaultTab ||
                showInboxExperience ||
                showDeliveryReports ||
                showSimpleCharacters ||
                showLongSmsToMms ||
                showSmsSendDelay ||
                showMmsAutoDownload ||
                showSmsSignature ||
                showQuickReplies

    val showNotificationsPrivacySection: Boolean
        get() =
            showNotifications ||
                showBatteryExemption ||
                showContacts ||
                showRootWarning ||
                showFlagSecure ||
                showOtpClipboard ||
                showAppLock ||
                showVaultAndBin ||
                showSpamAndBlocked

    val showBackupStorageSection: Boolean
        get() = showBackup || showAutoDelete || showSmartSorting

    val showAdvancedSection: Boolean
        get() = showDbEncryption || showDataManagement

    val showAboutSupportSection: Boolean
        get() = showAboutLegal || showInstallSummary || showHelpSupport

    val hasAnyMatch: Boolean
        get() =
            showMessagingSection ||
                showNotificationsPrivacySection ||
                showBackupStorageSection ||
                showAdvancedSection ||
                showAboutSupportSection
}

@Composable
@Suppress("LongMethod")
internal fun evaluateSettingsSearchVisibility(
    searchQuery: String,
    uiState: SettingsUiState,
    hasAppLockCallback: Boolean,
    hasVaultAndBinCallback: Boolean,
    hasSpamAndBlockedCallback: Boolean,
    hasBackupCallback: Boolean,
): SettingsSearchVisibility {
    val showAppearance =
        matchesSettingsSearch(
            searchQuery,
            "appearance theme dark light amoled font text size dynamic color",
            stringResource(R.string.settings_appearance_title),
            stringResource(R.string.settings_appearance_subtitle),
            stringResource(R.string.settings_chat_font_size_title),
            stringResource(R.string.settings_chat_font_size_subtitle),
            stringResource(R.string.settings_dynamic_color_title),
            stringResource(R.string.settings_dynamic_color_subtitle),
        )
    val showDefaultSms =
        matchesSettingsSearch(
            searchQuery,
            "default sms app role restore restricted unlock",
            stringResource(R.string.settings_default_sms_active_title),
            stringResource(R.string.settings_default_sms_inactive_title),
            stringResource(R.string.settings_default_sms_restore_cta),
        )
    val showSwipeGestures =
        matchesSettingsSearch(
            searchQuery,
            "inbox swipe gestures left right archive pin delete star",
            stringResource(R.string.settings_swipe_gestures_title),
            stringResource(R.string.settings_swipe_gestures_subtitle),
            stringResource(R.string.settings_swipe_left_title),
            stringResource(R.string.settings_swipe_right_title),
        )
    val showDefaultTab =
        matchesSettingsSearch(
            searchQuery,
            "default inbox tab personal transactions promotions starred",
            stringResource(R.string.settings_default_tab_title),
            stringResource(R.string.settings_default_tab_subtitle),
        )
    val showInboxExperience =
        matchesSettingsSearch(
            searchQuery,
            "inbox conversations preview density lines compact balanced comfortable " +
                "iphone tapback reactions emoji unanswered nudges reply follow up",
            stringResource(R.string.settings_inbox_experience_title),
            stringResource(R.string.settings_inbox_experience_subtitle),
            stringResource(R.string.settings_inbox_preview_density_title),
            stringResource(R.string.settings_inbox_preview_density_subtitle),
            stringResource(R.string.settings_iphone_reactions_title),
            stringResource(R.string.settings_iphone_reactions_subtitle),
            stringResource(R.string.settings_unanswered_nudges_title),
            stringResource(R.string.settings_unanswered_nudges_subtitle),
        )
    val showDeliveryReports =
        matchesSettingsSearch(
            searchQuery,
            "sms delivery reports carrier status",
            stringResource(R.string.settings_delivery_reports_title),
            stringResource(R.string.settings_delivery_reports_subtitle),
            stringResource(R.string.settings_delivery_reports_switch_label),
        )
    val showSimpleCharacters =
        matchesSettingsSearch(
            searchQuery,
            "simple characters gsm transliteration unicode sms",
            stringResource(R.string.settings_simple_characters_title),
            stringResource(R.string.settings_simple_characters_subtitle),
            stringResource(R.string.settings_simple_characters_switch_label),
        )
    val showLongSmsToMms =
        matchesSettingsSearch(
            searchQuery,
            "long text sms mms convert carrier limit always sms",
            stringResource(R.string.settings_long_sms_to_mms_title),
            stringResource(R.string.settings_long_sms_to_mms_subtitle),
            stringResource(R.string.settings_long_sms_to_mms_mode_carrier_default),
            stringResource(R.string.settings_long_sms_to_mms_mode_custom_threshold),
            stringResource(R.string.settings_long_sms_to_mms_mode_always_sms),
        )
    val showSmsSendDelay =
        matchesSettingsSearch(
            searchQuery,
            "delay before sending sms undo cancel timer seconds 3s 5s",
            stringResource(R.string.settings_sms_send_delay_title),
            stringResource(R.string.settings_sms_send_delay_subtitle),
            stringResource(R.string.settings_sms_send_delay_off),
            stringResource(R.string.settings_sms_send_delay_desc_off),
        )
    val showMmsAutoDownload =
        matchesSettingsSearch(
            searchQuery,
            "mms auto download roaming media group mass sms",
            stringResource(R.string.settings_mms_card_title),
            stringResource(R.string.settings_mms_card_subtitle),
            stringResource(R.string.settings_mms_auto_download_title),
            stringResource(R.string.settings_mms_auto_download_roaming_title),
            stringResource(R.string.settings_group_mms_default_title),
        )
    val showSmsSignature =
        matchesSettingsSearch(
            searchQuery,
            "sms signature global sim",
            stringResource(R.string.settings_sms_signature_title),
            stringResource(R.string.settings_sms_signature_subtitle),
        )
    val showQuickReplies =
        matchesSettingsSearch(
            searchQuery,
            "quick replies templates canned responses fast reply presets",
            stringResource(R.string.settings_quick_replies_title),
            stringResource(R.string.settings_quick_replies_subtitle),
        )
    val showNotifications =
        matchesSettingsSearch(
            searchQuery,
            "notifications preview hide sensitive alerts channels",
            stringResource(R.string.settings_notifications_title),
            stringResource(R.string.settings_notifications_subtitle),
            stringResource(R.string.settings_notifications_hide_previews_title),
            stringResource(R.string.settings_notifications_hide_previews_subtitle),
        )
    val showBatteryExemption =
        matchesSettingsSearch(
            searchQuery,
            "battery optimization exemption reliability background reminders scheduled sms oem xiaomi samsung oppo vivo unrestricted",
            stringResource(R.string.settings_battery_exemption_title),
            stringResource(R.string.settings_battery_exemption_subtitle),
            stringResource(R.string.settings_battery_oem_guide_header),
            stringResource(R.string.settings_battery_open_settings_cta),
        )
    val showContacts =
        !uiState.isContactsGranted &&
            matchesSettingsSearch(
                searchQuery,
                "contacts permission names",
                stringResource(R.string.settings_contacts_title),
                stringResource(R.string.settings_contacts_subtitle),
            )
    val showRootWarning =
        uiState.rootTamperStatus.isRiskDetected &&
            !uiState.isRootWarningDismissed &&
            matchesSettingsSearch(
                searchQuery,
                "root tamper security warning device",
                stringResource(R.string.settings_root_warning_title),
            )
    val showFlagSecure =
        matchesSettingsSearch(
            searchQuery,
            "block screenshots screen capture flag secure privacy",
            stringResource(R.string.settings_whole_app_flag_secure_title),
            stringResource(R.string.settings_whole_app_flag_secure_body),
        )
    val showOtpClipboard =
        matchesSettingsSearch(
            searchQuery,
            "otp clipboard auto clear verification code",
            stringResource(R.string.settings_otp_clipboard_title),
            stringResource(R.string.settings_otp_clipboard_body),
        )
    val showAppLock =
        hasAppLockCallback &&
            matchesSettingsSearch(
                searchQuery,
                "app lock pin biometric security",
                stringResource(R.string.settings_app_lock_title),
                stringResource(R.string.settings_app_lock_subtitle),
            )
    val showVaultAndBin =
        hasVaultAndBinCallback &&
            matchesSettingsSearch(
                searchQuery,
                "private vault recycle bin hidden trash",
                stringResource(R.string.settings_vault_bin_card_title),
                stringResource(R.string.settings_vault_bin_card_subtitle),
            )
    val showSpamAndBlocked =
        hasSpamAndBlockedCallback &&
            matchesSettingsSearch(
                searchQuery,
                "spam blocked numbers sender",
                stringResource(R.string.settings_spam_and_blocked_title),
                stringResource(R.string.settings_spam_and_blocked_subtitle),
            )
    val showBackup =
        hasBackupCallback &&
            matchesSettingsSearch(
                searchQuery,
                "encrypted backup restore export import",
                stringResource(R.string.settings_backup_card_title),
                stringResource(R.string.settings_backup_card_subtitle),
            )
    val showAutoDelete =
        matchesSettingsSearch(
            searchQuery,
            "auto delete cleanup retention otp promotions spam",
            stringResource(R.string.settings_auto_delete_title),
            stringResource(R.string.settings_auto_delete_subtitle),
        )
    val showSmartSorting =
        matchesSettingsSearch(
            searchQuery,
            "smart sorting rules folders create custom folder keyword move",
            stringResource(R.string.settings_smart_sorting_title),
            stringResource(R.string.settings_smart_sorting_subtitle),
            stringResource(R.string.settings_smart_sorting_create_folder_cta),
        )
    val showDbEncryption =
        matchesSettingsSearch(
            searchQuery,
            "database encryption key rotation rekey sqlcipher recovery advanced",
            stringResource(R.string.settings_db_encryption_title),
            stringResource(R.string.settings_db_encryption_body),
        )
    val showDataManagement =
        matchesSettingsSearch(
            searchQuery,
            "data management maintenance storage vacuum integrity cache erase wipe advanced",
            stringResource(R.string.settings_data_management_title),
            stringResource(R.string.settings_data_management_storage_header),
        )
    val showAboutLegal =
        matchesSettingsSearch(
            searchQuery,
            "about legal privacy policy licenses offline",
            stringResource(R.string.settings_about_legal_title),
            stringResource(R.string.settings_about_legal_subtitle),
        )
    val showInstallSummary =
        matchesSettingsSearch(
            searchQuery,
            "install source diagnostics version package network access export",
            stringResource(R.string.settings_summary_title),
            stringResource(R.string.settings_summary_copy_diagnostics_cta),
            stringResource(R.string.settings_export_diagnostics_file_cta),
        )
    val showHelpSupport =
        matchesSettingsSearch(
            searchQuery,
            "help support faq troubleshooting diagnostics",
            stringResource(R.string.settings_help_title),
            stringResource(R.string.settings_help_subtitle),
        )

    return SettingsSearchVisibility(
        showAppearance = showAppearance,
        showDefaultSms = showDefaultSms,
        showSwipeGestures = showSwipeGestures,
        showDefaultTab = showDefaultTab,
        showInboxExperience = showInboxExperience,
        showDeliveryReports = showDeliveryReports,
        showSimpleCharacters = showSimpleCharacters,
        showLongSmsToMms = showLongSmsToMms,
        showSmsSendDelay = showSmsSendDelay,
        showMmsAutoDownload = showMmsAutoDownload,
        showSmsSignature = showSmsSignature,
        showQuickReplies = showQuickReplies,
        showNotifications = showNotifications,
        showBatteryExemption = showBatteryExemption,
        showContacts = showContacts,
        showRootWarning = showRootWarning,
        showFlagSecure = showFlagSecure,
        showOtpClipboard = showOtpClipboard,
        showAppLock = showAppLock,
        showVaultAndBin = showVaultAndBin,
        showSpamAndBlocked = showSpamAndBlocked,
        showBackup = showBackup,
        showAutoDelete = showAutoDelete,
        showSmartSorting = showSmartSorting,
        showDbEncryption = showDbEncryption,
        showDataManagement = showDataManagement,
        showAboutLegal = showAboutLegal,
        showInstallSummary = showInstallSummary,
        showHelpSupport = showHelpSupport,
    )
}
