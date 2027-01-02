package com.mysmsapp.privatesms.feature.compose

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.telephony.SubscriptionManager
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.mysmsapp.privatesms.core.common.ConversationSignatureOverride
import com.mysmsapp.privatesms.core.common.KEY_ENTER_KEY_SENDS_MESSAGE
import com.mysmsapp.privatesms.core.common.PendingSendDelayEntry
import com.mysmsapp.privatesms.core.common.QuickReplyDefaults
import com.mysmsapp.privatesms.core.common.SafeActivityLauncher
import com.mysmsapp.privatesms.core.common.SendDelayCountdownCallbacks
import com.mysmsapp.privatesms.core.common.SendDelayCountdownCoordinator
import com.mysmsapp.privatesms.core.common.SendDelayExitAction
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.common.VoiceTypingSupport
import com.mysmsapp.privatesms.core.common.parseEnterKeySendsMessage
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.CustomQuickRepliesStore
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageVaultGuard
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.ContactAvatar
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.QuickReplyManagerBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.QuickReplyTemplateStrip
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPreset
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPresetResolver
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendSheetTestTags
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendTimeCalculator
import com.mysmsapp.privatesms.core.designsystem.component.StagedAttachmentKind
import com.mysmsapp.privatesms.core.designsystem.component.StagedPhotoTransform
import com.mysmsapp.privatesms.core.designsystem.component.UnsavedChangesDiscardDialog
import com.mysmsapp.privatesms.core.designsystem.component.enterToSendKeyEvent
import com.mysmsapp.privatesms.core.designsystem.component.openAppDetailsSettings
import com.mysmsapp.privatesms.core.designsystem.component.showAccessibleActionSnackbar
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.AndroidContactsResolver
import com.mysmsapp.privatesms.core.telephony.ContactLabelGroup
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.DefaultSystemCapabilitySnapshotCoordinator
import com.mysmsapp.privatesms.core.telephony.DualSimSelectionState
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.SmsEncoding
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import com.mysmsapp.privatesms.core.telephony.SmsSimpleCharacterTransliterator
import com.mysmsapp.privatesms.core.telephony.SystemCapabilitySnapshot
import com.mysmsapp.privatesms.core.telephony.SystemCapabilitySnapshotCoordinator
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachmentStore
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftAttachmentCodec
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftBudgetState
import com.mysmsapp.privatesms.core.telephony.mms.appendDraftAttachmentIfAbsent
import com.mysmsapp.privatesms.core.telephony.mms.carrier.AndroidMmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.LongSmsToMmsDecision
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.OutgoingMultiRecipientSendMode
import com.mysmsapp.privatesms.core.telephony.mms.carrier.OutgoingSendModeCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.carrier.OutgoingSendModePreferences
import com.mysmsapp.privatesms.core.telephony.mms.carrier.OutgoingSendModeSnapshot
import com.mysmsapp.privatesms.core.telephony.mms.inspectDraftAttachmentWithFallback
import com.mysmsapp.privatesms.core.telephony.mms.removeDraftAttachmentByUri
import com.mysmsapp.privatesms.core.telephony.mms.replaceDraftAttachmentByUri
import com.mysmsapp.privatesms.core.telephony.mms.shouldDeleteSupersededStagedAttachment
import com.mysmsapp.privatesms.core.telephony.mms.takeBestEffortPersistableReadGrants
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.ReminderRecurrenceCalculator
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledMmsAttachmentStagingException
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

private const val COMPOSE_DRAFT_DEBOUNCE_MS = 400L
internal const val COMPOSE_RECIPIENT_SIGNATURE_DEBOUNCE_MS = 300L
internal const val COMPOSE_CONTACT_PICKER_SEARCH_DEBOUNCE_MS = 120L
private const val COMPOSE_MAX_MULTI_MEDIA_ITEMS = 10
private const val COMPOSE_RECENT_CONTACTS_LIMIT = 8
private const val COMPOSE_RECENT_CONTACTS_PAGE_SIZE = 32
private const val COMPOSE_RECENT_CONTACTS_MAX_PAGES = 10

internal class PickPhoneDataUriContract : ActivityResultContract<Unit, Uri?>() {
    override fun createIntent(
        context: Context,
        input: Unit,
    ): Intent =
        Intent(Intent.ACTION_PICK).apply {
            type = ContactsContract.CommonDataKinds.Phone.CONTENT_TYPE
        }

    override fun parseResult(
        resultCode: Int,
        intent: Intent?,
    ): Uri? = if (resultCode == Activity.RESULT_OK) intent?.data else null
}

private enum class PendingContactPickAction {
    NONE,
    ADD_RECIPIENT,
    ATTACH_VCARD,
    INSERT_TEXT,
}

enum class MultiNumberContactPurpose {
    ADD_RECIPIENT,
    INSERT_TEXT,
}

object ComposeTestTags {
    const val RECIPIENTS_INPUT = "compose_recipients_input"
    const val BODY_INPUT = "compose_body_input"
    const val SEND_BUTTON = "compose_send_button"
    const val SCHEDULE_BUTTON = "compose_schedule_button"
    const val SCHEDULE_SHEET = "compose_schedule_sheet"
    const val SCHEDULE_PRESET_TONIGHT = "compose_schedule_preset_tonight"
    const val SCHEDULE_PRESET_TOMORROW = "compose_schedule_preset_tomorrow"
    const val SCHEDULE_PRESET_CUSTOM = "compose_schedule_preset_custom"
    const val CUSTOM_DATE_PLUS_DAY = "compose_custom_date_plus_day"
    const val CUSTOM_TIME_PLUS_HOUR = "compose_custom_time_plus_hour"
    const val CUSTOM_PICK_DATE_BUTTON = "compose_custom_pick_date_button"
    const val CUSTOM_PICK_TIME_BUTTON = "compose_custom_pick_time_button"
    const val CUSTOM_DATE_PICKER_DIALOG = "compose_custom_date_picker_dialog"
    const val CUSTOM_DATE_PICKER_CONFIRM = "compose_custom_date_picker_confirm"
    const val CUSTOM_TIME_PICKER_DIALOG = "compose_custom_time_picker_dialog"
    const val CUSTOM_TIME_PICKER_CONFIRM = "compose_custom_time_picker_confirm"
    const val CONFIRM_SCHEDULE_BUTTON = "compose_confirm_schedule_button"
    const val BACK_BUTTON = "compose_back_button"
    const val STATUS_BANNER = "compose_status_banner"
    const val STATUS_RETRY_BUTTON = "compose_status_retry_button"
    const val STATUS_REQUEST_ROLE_BUTTON = "compose_status_request_role_button"
    const val ROLE_WARNING_BANNER = "compose_role_warning_banner"
    const val REQUEST_ROLE_BUTTON = "compose_request_role_button"
    const val SEND_LOADING_INDICATOR = "compose_send_loading_indicator"
    const val SIM_CHIP = "compose_sim_chip"
    const val SEGMENT_COUNTER = "compose_segment_counter"
    const val SEGMENT_REMAINING_COUNTER = "compose_segment_remaining_counter"
    const val SIMPLE_CHARS_TOGGLE = "compose_simple_chars_toggle"
    const val SIM_PERMISSION_DIALOG = "compose_sim_permission_dialog"
    const val ATTACH_BUTTON = "compose_attach_button"
    const val ATTACHMENT_STRIP = "compose_attachment_strip"
    const val ATTACH_MENU_MEDIA = "compose_attach_menu_media"
    const val ATTACH_MENU_CONTACT_TEXT = "compose_attach_menu_contact_text"
    const val ATTACH_MENU_CONTACT = "compose_attach_menu_contact"
    const val ATTACH_MENU_FILES = "compose_attach_menu_files"
    const val PICK_CONTACT_BUTTON = "compose_pick_contact_button"
    const val CONTACT_SUGGESTIONS_CARD = "compose_contact_suggestions_card"
    const val RECENT_CONTACTS_HEADER = "compose_recent_contacts_header"
    const val OPEN_SYSTEM_CONTACTS_BUTTON = "compose_open_system_contacts_button"
    const val CONTACTS_PERMISSION_DIALOG = "compose_contacts_permission_dialog"
    const val CONTACTS_RATIONALE_SYSTEM_PICKER_BUTTON = "compose_contacts_rationale_system_picker_button"
    const val CONTACTS_PERMISSION_CARD = "compose_contacts_permission_card"
    const val CONTACTS_ALLOW_BUTTON = "compose_contacts_allow_button"
    const val CONTACTS_OPEN_SETTINGS_BUTTON = "compose_contacts_open_settings_button"
    const val MULTI_NUMBER_PICKER_DIALOG = "compose_multi_number_picker_dialog"
    const val ATTACHMENT_ERROR_BANNER = "compose_attachment_error_banner"
    const val SIGNATURE_PREVIEW = "compose_signature_preview"
    const val SIGNATURE_TOGGLE_BUTTON = "compose_signature_toggle_button"
    const val SIGNATURE_HIDDEN_ROW = "compose_signature_hidden_row"
    const val SIGNATURE_SHOW_BUTTON = "compose_signature_show_button"
    const val RECIPIENT_ERROR_TEXT = "compose_recipient_error_text"
    const val SCHEDULED_RECIPIENT_READONLY_NOTE = "compose_scheduled_recipient_readonly_note"
    const val SCHEDULE_ATTACHMENTS_NOTE = "compose_schedule_attachments_note"
    const val QUICK_REPLY_TOGGLE_BUTTON = "compose_quick_reply_toggle_button"
    const val QUICK_REPLY_STRIP = "compose_quick_reply_strip"
    const val QUICK_REPLY_MANAGE_CHIP = "compose_quick_reply_manage_chip"
    const val VOICE_TYPING_BUTTON = "compose_voice_typing_button"
    const val VOICE_TYPING_HINT_BANNER = "compose_voice_typing_hint_banner"
    const val MULTI_RECIPIENT_MODE_ROW = "compose_multi_recipient_mode_row"
    const val GROUP_MMS_MODE_CHIP = "compose_group_mms_mode_chip"
    const val MASS_SMS_MODE_CHIP = "compose_mass_sms_mode_chip"
    const val GROUP_MMS_CARRIER_DISABLED_NOTE = "compose_group_mms_carrier_disabled_note"
    const val MORE_OPTIONS_BUTTON = "compose_more_options_button"
    const val TOGGLE_SUBJECT_MENU_ITEM = "compose_toggle_subject_menu_item"
    const val SNACKBAR_HOST = "compose_snackbar_host"
    const val SUBJECT_INPUT = "compose_subject_input"
    const val SUBJECT_CLEAR_BUTTON = "compose_subject_clear_button"
    const val SUBJECT_COUNTER = "compose_subject_counter"
    const val SUBJECT_REQUIRES_MMS_NOTE = "compose_subject_requires_mms_note"
    const val SCHEDULE_SUBJECT_NOTE = "compose_schedule_subject_note"
    const val LONG_SMS_AUTO_MMS_ROW = "compose_long_sms_auto_mms_row"
    const val LONG_SMS_AUTO_MMS_NOTE = "compose_long_sms_auto_mms_note"
    const val FORCE_SMS_OVERRIDE_CHIP = "compose_force_sms_override_chip"
    const val SEND_DELAY_COUNTDOWN_BANNER = "compose_send_delay_countdown_banner"
    const val SEND_DELAY_CANCEL_BUTTON = "compose_send_delay_cancel_button"
    const val SEND_DELAY_PAUSE_RESUME_BUTTON = "compose_send_delay_pause_resume_button"
    const val SEND_DELAY_EXTEND_BUTTON = "compose_send_delay_extend_button"
    const val SEND_DELAY_SEND_NOW_BUTTON = "compose_send_delay_send_now_button"

    fun contactSuggestionRow(index: Int): String = "compose_contact_suggestion_$index"

    fun quickReplyChip(index: Int): String = "compose_quick_reply_chip_$index"

    const val SEND_SIM_PICKER_SHEET = "compose_send_sim_picker_sheet"
    const val SEND_SIM_PICKER_CANCEL_BUTTON = "compose_send_sim_picker_cancel_button"
    const val GROUPS_BUTTON = "compose_groups_button"
    const val SAVE_LIST_BUTTON = "compose_save_list_button"
    const val RECIPIENT_GROUPS_SHEET = "compose_recipient_groups_sheet"
    const val GROUPS_SHEET_CONTACTS_PERMISSION_ROW = "compose_groups_sheet_contacts_permission_row"
    const val GROUPS_SHEET_ALLOW_CONTACTS_BUTTON = "compose_groups_sheet_allow_contacts_button"
    const val GROUPS_SHEET_EMPTY_LABELS_TEXT = "compose_groups_sheet_empty_labels_text"
    const val GROUPS_SHEET_EMPTY_SAVED_LISTS_TEXT = "compose_groups_sheet_empty_saved_lists_text"
    const val SAVE_LIST_DIALOG = "compose_save_list_dialog"
    const val SAVE_LIST_NAME_INPUT = "compose_save_list_name_input"
    const val SAVE_LIST_CONFIRM_BUTTON = "compose_save_list_confirm_button"
    const val SAVE_LIST_CANCEL_BUTTON = "compose_save_list_cancel_button"
    const val SAVE_LIST_ERROR_TEXT = "compose_save_list_error_text"
    const val SCHEDULED_EDIT_DISCARD_DIALOG = "compose_scheduled_edit_discard_dialog"
    const val SCHEDULED_EDIT_DISCARD_CONFIRM_BUTTON = "compose_scheduled_edit_discard_confirm_button"
    const val SCHEDULED_EDIT_DISCARD_KEEP_BUTTON = "compose_scheduled_edit_discard_keep_button"
    const val CONTACT_PICKER_SHEET = "compose_contact_picker_sheet"
    const val CONTACT_PICKER_SEARCH_INPUT = "compose_contact_picker_search_input"
    const val CONTACT_PICKER_SEARCH_CLEAR = "compose_contact_picker_search_clear"
    const val CONTACT_PICKER_LIST = "compose_contact_picker_list"
    const val CONTACT_PICKER_SELECTED_COUNT = "compose_contact_picker_selected_count"
    const val CONTACT_PICKER_ADD_BUTTON = "compose_contact_picker_add_button"
    const val CONTACT_PICKER_CANCEL_BUTTON = "compose_contact_picker_cancel_button"
    const val CONTACT_PICKER_EMPTY_STATE = "compose_contact_picker_empty_state"
    const val EXISTING_CONVERSATION_BANNER = "compose_existing_conversation_banner"
    const val OPEN_EXISTING_CONVERSATION_BUTTON = "compose_open_existing_conversation_button"

    fun contactPickerRow(contactKey: String): String = "compose_contact_picker_row_$contactKey"

    fun contactPickerNumberRow(phoneKey: String): String = "compose_contact_picker_number_$phoneKey"

    fun sendSimPickerOption(subscriptionId: Int): String = "compose_send_sim_picker_option_$subscriptionId"

    fun recipientChip(index: Int): String = "compose_recipient_chip_$index"

    fun recipientChipRemove(index: Int): String = "compose_recipient_chip_remove_$index"

    fun scheduledAttachmentItem(index: Int): String = "compose_scheduled_attachment_$index"
}

private val ComposeScheduleSendSheetTestTags =
    ScheduleSendSheetTestTags(
        sheet = ComposeTestTags.SCHEDULE_SHEET,
        presetLaterToday = ComposeTestTags.SCHEDULE_PRESET_TONIGHT,
        presetTomorrowMorning = ComposeTestTags.SCHEDULE_PRESET_TOMORROW,
        presetCustom = ComposeTestTags.SCHEDULE_PRESET_CUSTOM,
        customPlusDay = ComposeTestTags.CUSTOM_DATE_PLUS_DAY,
        customPlusHour = ComposeTestTags.CUSTOM_TIME_PLUS_HOUR,
        confirmButton = ComposeTestTags.CONFIRM_SCHEDULE_BUTTON,
        customPickDateButton = ComposeTestTags.CUSTOM_PICK_DATE_BUTTON,
        customPickTimeButton = ComposeTestTags.CUSTOM_PICK_TIME_BUTTON,
        datePickerDialog = ComposeTestTags.CUSTOM_DATE_PICKER_DIALOG,
        datePickerConfirmButton = ComposeTestTags.CUSTOM_DATE_PICKER_CONFIRM,
        timePickerDialog = ComposeTestTags.CUSTOM_TIME_PICKER_DIALOG,
        timePickerConfirmButton = ComposeTestTags.CUSTOM_TIME_PICKER_CONFIRM,
    )

enum class SchedulePresetOption {
    TONIGHT,
    TOMORROW_MORNING,
    CUSTOM,
}

enum class ComposeRetryAction {
    SEND,
    SCHEDULE,
}

sealed interface ComposePendingSimPickerAction {
    data object SendNow : ComposePendingSimPickerAction

    data class Schedule(
        val scheduledEpochMillis: Long,
    ) : ComposePendingSimPickerAction
}

enum class MultiRecipientSendMode {
    GROUP_MMS,
    MASS_SMS,
}

/**
 * Read-only summary of an encrypted staged MMS attachment hydrated for scheduled MMS editing.
 * Intentionally omits raw app-private file paths and cryptographic metadata.
 */
data class ScheduledMmsAttachmentSummary(
    val attachmentUuid: String,
    val contentType: String,
    val displayName: String,
    val plaintextByteSize: Long,
) {
    val kind: StagedAttachmentKind
        get() {
            val normalized = contentType.trim().lowercase(Locale.ROOT)
            return when {
                normalized.startsWith("image/") -> StagedAttachmentKind.IMAGE
                normalized.startsWith("video/") -> StagedAttachmentKind.VIDEO
                normalized.startsWith("audio/") -> StagedAttachmentKind.AUDIO
                normalized == "text/x-vcard" || normalized == "text/vcard" -> StagedAttachmentKind.VCARD
                else -> StagedAttachmentKind.FILE
            }
        }
}

data class ScheduledEditBaseline(
    val body: String,
    val subject: String,
    val selectedSubscriptionId: Int,
    val customScheduledEpochMillis: Long?,
    val selectedRecurrenceRule: String?,
    val selectedRecurrenceEndEpochMillis: Long?,
    val selectedRecurrenceMaxOccurrences: Int?,
    val scheduleAskBeforeSending: Boolean = false,
)

internal var composeUiStateTransliterator: (String) -> String =
    SmsSimpleCharacterTransliterator::transliterate

data class ComposeSubjectRemovalUndoEvent(
    val id: Long,
    val removedSubject: String,
)

data class ComposeUiState(
    val recipients: String = "",
    val body: String = "",
    val pendingAttachments: List<DraftMmsAttachment> = emptyList(),
    val scheduledMmsAttachments: List<ScheduledMmsAttachmentSummary> = emptyList(),
    val mmsBudget: MmsDraftBudgetState? = null,
    val isSmsRoleHeld: Boolean = true,
    val isSending: Boolean = false,
    val statusMessage: String? = null,
    val statusText: ComposeUiText? = null,
    val isStatusError: Boolean = false,
    val lastFailedAction: ComposeRetryAction? = null,
    val sentSuccessfully: Boolean = false,
    val sentConfirmationMessage: String? = null,
    val sentConfirmationText: ComposeUiText? = null,
    val sentCompletion: ComposeSendCompletion? = null,
    val existingConversationTarget: ComposeExistingConversationTarget? = null,
    val scheduledSuccessfully: Boolean = false,
    val scheduledConfirmationMessage: String? = null,
    val scheduledConfirmationText: ComposeUiText? = null,
    val availableSims: List<ActiveSimSlot> = emptyList(),
    val selectedSubscriptionId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
    val hasReadPhoneStatePermission: Boolean = false,
    val showSimPermissionRationale: Boolean = false,
    val askSimEveryTime: Boolean = false,
    val hasManualSimSelection: Boolean = false,
    val showSendSimPickerSheet: Boolean = false,
    val pendingSimPickerAction: ComposePendingSimPickerAction = ComposePendingSimPickerAction.SendNow,
    val hasReadContactsPermission: Boolean = false,
    val showContactsPermissionRationale: Boolean = false,
    val contactsPermissionDeniedOnce: Boolean = false,
    val contactSuggestions: List<ContactSummary> = emptyList(),
    val multiNumberContactChoices: List<ContactSummary> = emptyList(),
    val multiNumberContactPurpose: MultiNumberContactPurpose = MultiNumberContactPurpose.ADD_RECIPIENT,
    val editingScheduleUuid: String? = null,
    val isEditingScheduledMms: Boolean = false,
    val scheduledEditBaseline: ScheduledEditBaseline? = null,
    val showScheduleSheet: Boolean = false,
    val canScheduleExactAlarms: Boolean = true,
    val selectedPreset: SchedulePresetOption = SchedulePresetOption.TOMORROW_MORNING,
    val customScheduledEpochMillis: Long? = null,
    val selectedRecurrenceRule: String? = null,
    val selectedRecurrenceEndEpochMillis: Long? = null,
    val selectedRecurrenceMaxOccurrences: Int? = null,
    val scheduleAskBeforeSending: Boolean = false,
    val scheduleValidationError: String? = null,
    val scheduleValidationErrorText: ComposeUiText? = null,
    val isDraftSaved: Boolean = false,
    val recipientValidationError: String? = null,
    val recipientValidationErrorText: ComposeUiText? = null,
    val attachmentValidationError: String? = null,
    val attachmentValidationErrorText: ComposeUiText? = null,
    val globalSignature: String = "",
    val perSimSignatures: Map<Int, String> = emptyMap(),
    val isSignatureEnabled: Boolean = true,
    val isSignatureHiddenForSession: Boolean = false,
    val conversationSignatureOverride: ConversationSignatureOverride = ConversationSignatureOverride.Inherit,
    val quickReplyTemplates: List<String> = QuickReplyDefaults.DEFAULT_TEMPLATES,
    val quickReplyErrorEvent: QuickReplyPersistenceError? = null,
    val voiceTypingHintMessage: String? = null,
    val selectedRecipients: List<SelectedRecipientChip> = emptyList(),
    val recipientQuery: String = "",
    val recentContacts: List<ContactSummary> = emptyList(),
    val simpleCharactersEnabled: Boolean = false,
    val multiRecipientSendMode: MultiRecipientSendMode = MultiRecipientSendMode.GROUP_MMS,
    val isCarrierGroupMmsEnabled: Boolean = true,
    val simHighlightColors: Map<Int, Int> = emptyMap(),
    val subject: String = "",
    val isSubjectFieldVisible: Boolean = false,
    val subjectRemovalUndoEvent: ComposeSubjectRemovalUndoEvent? = null,
    val outgoingSendMode: OutgoingSendModeSnapshot = OutgoingSendModeSnapshot(),
    val forceSmsForLongDraft: Boolean = false,
    val smsSendDelaySeconds: Int = 0,
    val enterKeySendsMessage: Boolean = false,
    val pendingSmsSendCountdownSeconds: Int? = null,
    val isPendingSmsSendPaused: Boolean = false,
    val showRecipientGroupsSheet: Boolean = false,
    val isLoadingContactLabels: Boolean = false,
    val contactLabels: List<ContactLabelGroup> = emptyList(),
    val showContactPickerSheet: Boolean = false,
    val isLoadingAllContacts: Boolean = false,
    val allContacts: List<ContactSummary> = emptyList(),
    val contactPickerSearchQuery: String = "",
    val filteredContactPickerGroups: List<MultiSelectContactGroup> = emptyList(),
    val preExpandedContactGroupIds: Set<String> = emptySet(),
    val contactPickerDraftSelection: Map<String, SelectedRecipientChip> = emptyMap(),
    val contactPickerExpandedGroupIds: Set<String> = emptySet(),
    val savedRecipientLists: List<SavedRecipientList> = emptyList(),
    val savedRecipientListSheetFeedback: SavedRecipientListSheetFeedback? = null,
    val showSaveListDialog: Boolean = false,
    val saveListDialogTargetId: String? = null,
    val saveListDialogInitialName: String = "",
    val saveListDialogError: String? = null,
    val saveListDialogErrorText: ComposeUiText? = null,
) {
    val canSaveRecipientList: Boolean
        get() = !isEditingScheduledSms && !isSendCountdownActive && parsedRecipients.size >= 2

    val canShowExistingConversationBanner: Boolean
        get() =
            existingConversationTarget != null &&
                !isEditingScheduledSms &&
                !isSendCountdownActive &&
                !isSending

    val isSendCountdownActive: Boolean
        get() = (pendingSmsSendCountdownSeconds ?: 0) > 0

    val normalizedSubject: String?
        get() = normalizeMmsSubjectForSend(subject)

    val hasSubject: Boolean
        get() = normalizedSubject != null

    val activeSignature: String?
        get() =
            SmsSignatureResolver.resolveActiveSignature(
                isSignatureEnabled = isSignatureEnabled,
                globalSignature = globalSignature,
                perSimSignatures = perSimSignatures,
                selectedSubscriptionId = selectedSubscriptionId,
                conversationOverride = conversationSignatureOverride,
                isSignatureHiddenForSession = isSignatureHiddenForSession,
            )

    val hasConfiguredSignature: Boolean
        get() =
            conversationSignatureOverride !is ConversationSignatureOverride.Disabled &&
                SmsSignatureResolver.resolveActiveSignature(
                    isSignatureEnabled = true,
                    globalSignature = globalSignature,
                    perSimSignatures = perSimSignatures,
                    selectedSubscriptionId = selectedSubscriptionId,
                    conversationOverride = conversationSignatureOverride,
                    isSignatureHiddenForSession = false,
                ) != null

    val rawBodyWithSignature: String by lazy {
        SmsSignatureResolver.applySignatureToBody(body = body, activeSignature = activeSignature)
    }

    val smsBodyWithSignature: String by lazy {
        if (simpleCharactersEnabled) {
            composeUiStateTransliterator(rawBodyWithSignature)
        } else {
            rawBodyWithSignature
        }
    }

    val effectiveBodyWithSignature: String by lazy {
        if (simpleCharactersEnabled && !isMmsMode) {
            smsBodyWithSignature
        } else {
            rawBodyWithSignature
        }
    }

    internal fun toPendingSmsSendSignatureContext(): PendingSmsSendSignatureContext =
        PendingSmsSendSignatureContext(
            rawBody = body,
            isSignatureEnabled = isSignatureEnabled,
            globalSignature = globalSignature,
            perSimSignatures = perSimSignatures,
            isSignatureHiddenForSession = isSignatureHiddenForSession,
            simpleCharactersEnabled = simpleCharactersEnabled,
        )

    internal fun smsBodyForSignatureOverride(
        conversationOverride: ConversationSignatureOverride,
        subscriptionId: Int = selectedSubscriptionId,
    ): String =
        toPendingSmsSendSignatureContext().toSmsBody(
            conversationOverride = conversationOverride,
            subscriptionId = subscriptionId,
        )

    val parsedRecipients: List<String>
        get() {
            val combined = ArrayList<String>(selectedRecipients.size + 2)
            val seen = HashSet<String>()
            for (chip in selectedRecipients) {
                val cleaned = chip.phoneNumber.trim()
                if (cleaned.isNotEmpty() && seen.add(cleaned)) {
                    combined += cleaned
                }
            }
            val rawTail =
                if (selectedRecipients.isNotEmpty()) {
                    recipientQuery
                } else {
                    recipients
                }
            for (part in rawTail.split(',', ';', '\n')) {
                val cleaned = part.trim()
                if (cleaned.isNotEmpty() && seen.add(cleaned)) {
                    combined += cleaned
                }
            }
            return combined
        }

    val hasMultipleRecipients: Boolean
        get() = parsedRecipients.size > 1

    val hasAnyAttachments: Boolean
        get() = pendingAttachments.isNotEmpty() || scheduledMmsAttachments.isNotEmpty()

    val effectiveMultiRecipientSendMode: MultiRecipientSendMode
        get() =
            when {
                isEditingScheduledMms || hasAnyAttachments || hasSubject -> MultiRecipientSendMode.GROUP_MMS
                !isCarrierGroupMmsEnabled -> MultiRecipientSendMode.MASS_SMS
                else -> multiRecipientSendMode
            }

    val isMassSmsMode: Boolean
        get() =
            hasMultipleRecipients &&
                !isEditingScheduledMms &&
                !hasAnyAttachments &&
                !hasSubject &&
                effectiveMultiRecipientSendMode == MultiRecipientSendMode.MASS_SMS

    val longSmsConversionDecision: LongSmsToMmsDecision by lazy {
        outgoingSendMode.evaluateLongSms(smsBodyWithSignature)
    }

    val isLongSmsAutoMms: Boolean by lazy {
        !isEditingScheduledSms &&
            !hasMultipleRecipients &&
            !hasAnyAttachments &&
            !hasSubject &&
            !forceSmsForLongDraft &&
            longSmsConversionDecision.shouldConvertToMms
    }

    val isMmsMode: Boolean by lazy {
        isEditingScheduledMms ||
            hasAnyAttachments ||
            hasSubject ||
            (hasMultipleRecipients && !isMassSmsMode) ||
            isLongSmsAutoMms
    }

    val canSend: Boolean
        get() =
            isSmsRoleHeld &&
                !isSending &&
                !isSendCountdownActive &&
                parsedRecipients.isNotEmpty() &&
                (body.isNotBlank() || pendingAttachments.isNotEmpty() || hasSubject)

    val canSchedule: Boolean
        get() =
            isSmsRoleHeld &&
                !isSending &&
                !isSendCountdownActive &&
                parsedRecipients.isNotEmpty() &&
                (body.isNotBlank() || hasAnyAttachments || hasSubject)

    val isEditingScheduledSms: Boolean
        get() = !editingScheduleUuid.isNullOrBlank()

    val hasUnsavedScheduledEdits: Boolean
        get() {
            val baseline = scheduledEditBaseline ?: return false
            if (!isEditingScheduledSms || scheduledSuccessfully) return false
            val currentEffectiveEndEpochMillis =
                if (selectedRecurrenceRule == null) null else selectedRecurrenceEndEpochMillis
            val currentEffectiveMaxOccurrences =
                if (selectedRecurrenceRule == null) null else selectedRecurrenceMaxOccurrences
            val baselineEffectiveEndEpochMillis =
                if (baseline.selectedRecurrenceRule == null) null else baseline.selectedRecurrenceEndEpochMillis
            val baselineEffectiveMaxOccurrences =
                if (baseline.selectedRecurrenceRule == null) null else baseline.selectedRecurrenceMaxOccurrences
            return body != baseline.body ||
                subject != baseline.subject ||
                selectedSubscriptionId != baseline.selectedSubscriptionId ||
                selectedPreset != SchedulePresetOption.CUSTOM ||
                customScheduledEpochMillis != baseline.customScheduledEpochMillis ||
                selectedRecurrenceRule != baseline.selectedRecurrenceRule ||
                currentEffectiveEndEpochMillis != baselineEffectiveEndEpochMillis ||
                currentEffectiveMaxOccurrences != baselineEffectiveMaxOccurrences ||
                scheduleAskBeforeSending != baseline.scheduleAskBeforeSending
        }

    val canEditSubject: Boolean
        get() = !isEditingScheduledSms || isEditingScheduledMms

    val shouldShowSubjectField: Boolean
        get() = canEditSubject && (isSubjectFieldVisible || subject.isNotBlank())

    val effectiveRecipientQuery: String
        get() =
            if (selectedRecipients.isNotEmpty()) {
                recipientQuery
            } else {
                recipientQuery.ifEmpty { ComposeRecipientHelpers.activeRecipientToken(recipients) }
            }

    val displayedContactSuggestions: List<ContactSummary>
        get() {
            val rawSuggestions =
                if (effectiveRecipientQuery.isBlank()) {
                    recentContacts
                } else {
                    contactSuggestions
                }
            return ComposeRecipientChipHelpers.filterUnselectedSuggestions(
                suggestions = rawSuggestions,
                selectedRecipients = selectedRecipients,
            )
        }

    val isShowingRecentContacts: Boolean
        get() = effectiveRecipientQuery.isBlank() && displayedContactSuggestions.isNotEmpty()

    val shouldShowInlineContactsPermissionCard: Boolean
        get() =
            !hasReadContactsPermission &&
                effectiveRecipientQuery.any { it.isLetter() }

    val dualSimState: DualSimSelectionState
        get() =
            DualSimSelectionState(
                availableSims = availableSims,
                selectedSubscriptionId = selectedSubscriptionId,
                hasReadPhoneStatePermission = hasReadPhoneStatePermission,
                showSimPermissionRationale = showSimPermissionRationale,
                askEveryTime = askSimEveryTime && !isEditingScheduledSms,
            )

    val shouldPromptForSimBeforeSend: Boolean
        get() = !isEditingScheduledSms && dualSimState.requiresSimPromptBeforeSend

    val selectedSim: ActiveSimSlot?
        get() = dualSimState.selectedSim

    val selectedSimChipLabel: String
        get() = dualSimState.selectedSimChipLabel

    internal fun withDualSimState(simState: DualSimSelectionState): ComposeUiState =
        copy(
            availableSims = simState.availableSims,
            selectedSubscriptionId = simState.selectedSubscriptionId,
            hasReadPhoneStatePermission = simState.hasReadPhoneStatePermission,
            showSimPermissionRationale = simState.showSimPermissionRationale,
        )
}

/**
 * ViewModel for user-confirmed immediate and scheduled SMS/MMS composition (`SPEC.md` Section 4.1 & 4.8).
 * Never auto-sends external `sms:` / `smsto:` payloads; dispatches via [OutboundSmsCustodyHandler]
 * or [MmsTransportCoordinator] strictly on explicit user tap of [onSendClicked], or schedules via
 * [ScheduledSmsRadioDispatcher] strictly on explicit tap of [onConfirmScheduleClicked].
 */
@HiltViewModel
@Suppress("LargeClass", "LongParameterList")
class ComposeViewModel(
    savedStateHandle: SavedStateHandle,
    private val smsRoleController: SmsRoleController,
    private val outboundSmsCustodyHandler: OutboundSmsCustodyHandler,
    private val activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    private val mmsTransportCoordinator: MmsTransportCoordinator? = null,
    private val mmsAttachmentUriLoader: MmsAttachmentUriLoader? = null,
    private val mmsCarrierConfigResolver: MmsCarrierConfigResolver? = null,
    private val mmsAttachmentPreparer: MmsAttachmentPreparer = MmsAttachmentPreparer(),
    private val scheduledSmsRadioDispatcher: ScheduledSmsRadioDispatcher? = null,
    private val scheduledMessageLedgerDao: ScheduledMessageLedgerDao? = null,
    private val exactAlarmCapability: ExactAlarmCapability? = null,
    private val appMetadataDao: AppMetadataDao? = null,
    private val telephonyThreadRepository: TelephonyThreadRepository? = null,
    private val contactsResolver: ContactsResolver = EmptyContactsResolver,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val inboxThreadSummaryDao: InboxThreadSummaryDao? = null,
    private val boundedMessageQueryDao: BoundedMessageQueryDao? = null,
    private val mmsSmsManagerGateway: MmsSmsManagerGateway? = null,
    private val outgoingSendModeCoordinator: OutgoingSendModeCoordinator? = null,
    private val systemCapabilityCoordinator: SystemCapabilitySnapshotCoordinator? = null,
    private val recipientSignatureDebounceMs: Long = COMPOSE_RECIPIENT_SIGNATURE_DEBOUNCE_MS,
    private val customQuickRepliesStore: CustomQuickRepliesStore? = null,
    private val draftMmsAttachmentStore: DraftMmsAttachmentStore? = null,
    private val vaultMembershipResolver: VaultMembershipResolver? = null,
    private val contactPickerSearchDebounceMs: Long = COMPOSE_CONTACT_PICKER_SEARCH_DEBOUNCE_MS,
    private val contactSearchDebounceMs: Long = COMPOSE_CONTACT_PICKER_SEARCH_DEBOUNCE_MS,
    private val vaultAuthSessionManager: VaultAuthSessionManager? = null,
) : ViewModel() {
    internal data class ScheduledMessageCreateArgs(
        val recipientList: List<String>,
        val bodyText: String,
        val isMms: Boolean,
        val mmsSubject: String?,
        val attachments: List<DraftMmsAttachment>,
        val subId: Int?,
        val simLabel: String?,
        val scheduledForEpochMillis: Long,
        val nowEpochMillis: Long,
        val askBeforeSending: Boolean = false,
    )

    internal var scheduledMessageUpdaterOverride:
        (suspend (ScheduledMessageUpdateArgs) -> com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts?)? =
        null

    internal var scheduledMessageCreatorOverride: (suspend (ScheduledMessageCreateArgs) -> Boolean)? = null

    private val effectiveCustomQuickRepliesStore: CustomQuickRepliesStore? =
        customQuickRepliesStore ?: appMetadataDao?.let(::CustomQuickRepliesStore)

    @Inject
    @Suppress("LongParameterList")
    constructor(
        savedStateHandle: SavedStateHandle,
        smsRoleController: SmsRoleController,
        outboundSmsCustodyHandler: OutboundSmsCustodyHandler,
        activeSimProvider: ActiveSimProvider,
        mmsTransportCoordinator: MmsTransportCoordinator,
        mmsAttachmentUriLoader: MmsAttachmentUriLoader,
        mmsCarrierConfigResolver: MmsCarrierConfigResolver,
        mmsAttachmentPreparer: MmsAttachmentPreparer,
        scheduledSmsRadioDispatcher: ScheduledSmsRadioDispatcher,
        scheduledMessageLedgerDao: ScheduledMessageLedgerDao,
        exactAlarmCapability: ExactAlarmCapability,
        appMetadataDao: AppMetadataDao,
        telephonyThreadRepository: TelephonyThreadRepository,
        contactsResolver: ContactsResolver,
        boundedMessageQueryDao: BoundedMessageQueryDao,
        mmsSmsManagerGateway: MmsSmsManagerGateway,
        outgoingSendModeCoordinator: OutgoingSendModeCoordinator,
        systemCapabilityCoordinator: SystemCapabilitySnapshotCoordinator,
        customQuickRepliesStore: CustomQuickRepliesStore,
        draftMmsAttachmentStore: DraftMmsAttachmentStore,
        vaultMembershipResolver: VaultMembershipResolver,
        vaultAuthSessionManager: VaultAuthSessionManager,
    ) : this(
        savedStateHandle = savedStateHandle,
        smsRoleController = smsRoleController,
        outboundSmsCustodyHandler = outboundSmsCustodyHandler,
        activeSimProvider = activeSimProvider,
        mmsTransportCoordinator = mmsTransportCoordinator,
        mmsAttachmentUriLoader = mmsAttachmentUriLoader,
        mmsCarrierConfigResolver = mmsCarrierConfigResolver,
        mmsAttachmentPreparer = mmsAttachmentPreparer,
        scheduledSmsRadioDispatcher = scheduledSmsRadioDispatcher,
        scheduledMessageLedgerDao = scheduledMessageLedgerDao,
        exactAlarmCapability = exactAlarmCapability,
        appMetadataDao = appMetadataDao,
        telephonyThreadRepository = telephonyThreadRepository,
        contactsResolver = contactsResolver,
        ioDispatcher = Dispatchers.IO,
        inboxThreadSummaryDao = null,
        boundedMessageQueryDao = boundedMessageQueryDao,
        mmsSmsManagerGateway = mmsSmsManagerGateway,
        outgoingSendModeCoordinator = outgoingSendModeCoordinator,
        systemCapabilityCoordinator = systemCapabilityCoordinator,
        recipientSignatureDebounceMs = COMPOSE_RECIPIENT_SIGNATURE_DEBOUNCE_MS,
        customQuickRepliesStore = customQuickRepliesStore,
        draftMmsAttachmentStore = draftMmsAttachmentStore,
        vaultMembershipResolver = vaultMembershipResolver,
        contactPickerSearchDebounceMs = COMPOSE_CONTACT_PICKER_SEARCH_DEBOUNCE_MS,
        contactSearchDebounceMs = COMPOSE_CONTACT_PICKER_SEARCH_DEBOUNCE_MS,
        vaultAuthSessionManager = vaultAuthSessionManager,
    )

    private var contactSearchJob: Job? = null
    private var recentContactsJob: Job? = null
    private var contactLabelsJob: Job? = null
    private var allContactsJob: Job? = null
    private var contactPickerFilterJob: Job? = null
    private var latestContactsGeneration: Long = 0L
    private var loadedContactPickerGeneration: Long? = null
    private var cachedContactPickerGroups: List<MultiSelectContactGroup> = emptyList()
    private var multiNumberGroupIdsByPhoneKey: Map<String, Set<String>> = emptyMap()
    private var cachedRecentCandidateAddresses: List<String>? = null
    private var cachedFallbackInboxSummaries: List<InboxThreadSummaryEntity>? = null
    private var hasLoadedRecentContacts: Boolean = false

    private val initialRoute = savedStateHandle.toRoute<ComposeDestination>()
    private val initialRecipients = initialRoute.recipients
    private val initialBody = initialRoute.body
    private val initialScheduleUuid =
        initialRoute.scheduleUuid.takeIf { it.isNotBlank() }
    private val initialOpenScheduleSheet = initialRoute.openSchedule
    private val initialAttachmentUris =
        ComposeDestination.decodeAttachmentUris(initialRoute.attachmentUris)

    private val effectiveCapabilityCoordinator: SystemCapabilitySnapshotCoordinator =
        systemCapabilityCoordinator
            ?: DefaultSystemCapabilitySnapshotCoordinator(
                activeSimProvider = activeSimProvider,
                smsRoleController = smsRoleController,
                exactAlarmCapability = exactAlarmCapability,
                ioDispatcher = ioDispatcher,
            )

    private val _uiState = MutableStateFlow(buildInitialUiState())
    val uiState: StateFlow<ComposeUiState> = _uiState.asStateFlow()
    private val draftStorage =
        ComposeDraftStorage(
            appMetadataDao = appMetadataDao,
            telephonyThreadRepository = telephonyThreadRepository,
            ioDispatcher = ioDispatcher,
            draftMmsAttachmentStore = draftMmsAttachmentStore,
            mmsAttachmentUriLoader = mmsAttachmentUriLoader,
        )
    private val savedListsStorage =
        ComposeSavedListsStorage(
            appMetadataDao = appMetadataDao,
            ioDispatcher = ioDispatcher,
        )
    private val existingConversationResolver =
        ComposeExistingConversationResolver(
            vaultMembershipResolver = vaultMembershipResolver,
            appMetadataDao = appMetadataDao,
            boundedMessageQueryDao = boundedMessageQueryDao,
            inboxThreadSummaryDao = inboxThreadSummaryDao,
            telephonyThreadRepository = telephonyThreadRepository,
        )
    private val draftHandoffCoordinator =
        ComposeDraftHandoffCoordinator(
            appMetadataDao = appMetadataDao,
            telephonyThreadRepository = telephonyThreadRepository,
            draftStorage = draftStorage,
            ioDispatcher = ioDispatcher,
        )
    private var draftPersistJob: Job? = null
    private var attachmentStagingJob: Job? = null
    private var accessibilityRecommendedSendDelayMillis: Long? = null

    @Volatile
    private var suppressDraftPersistOnExit: Boolean = false

    @Volatile
    private var isHandingOffExistingConversation: Boolean = false

    @Volatile
    private var hasLoadedSmsSendDelay: Boolean = false
    internal var sendDelayTickMillis: Long = DEFAULT_SMS_SEND_DELAY_TICK_MS
    private val sendDelayCoordinator =
        SendDelayCountdownCoordinator(
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
            callbacks =
                SendDelayCountdownCallbacks<PendingSmsSendSnapshot>(
                    onEntryChanged = ::onPendingSmsSendEntryChanged,
                    onCountdownExpired = ::dispatchSmsNow,
                    onSendNow = ::dispatchSmsNow,
                    onFlushSendOnExit = ::flushUnpausedSmsSendOnExit,
                    onPreservePausedDraftOnExit = { preservePausedComposeDraftOnExit() },
                ),
            tickMillisProvider = { sendDelayTickMillis },
        )
    private val effectiveSendModeCoordinator: OutgoingSendModeCoordinator =
        outgoingSendModeCoordinator
            ?: OutgoingSendModeCoordinator(
                appMetadataDao = appMetadataDao,
                carrierConfigResolver =
                    mmsCarrierConfigResolver
                        ?: mmsSmsManagerGateway?.let(::AndroidMmsCarrierConfigResolver),
            )
    private val overriddenPerSimSignatureIds: MutableSet<Int> = ConcurrentHashMap.newKeySet<Int>()
    private var hasUserToggledSimpleCharacters: Boolean = false
    private var hasManualMultiRecipientSendModeOverride: Boolean = false
    private val quickReplyTemplatesController =
        QuickReplyTemplatesController(
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
            store = effectiveCustomQuickRepliesStore,
            uiState = _uiState,
            readTemplates = { it.quickReplyTemplates },
            withTemplates = { state, templates -> state.copy(quickReplyTemplates = templates) },
            canMutate = { !it.isSendCountdownActive },
            onPersistenceError = { error ->
                _uiState.update { it.copy(quickReplyErrorEvent = error) }
            },
            onMutationSucceeded = {
                _uiState.update { current ->
                    if (current.quickReplyErrorEvent == null) {
                        current
                    } else {
                        current.copy(quickReplyErrorEvent = null)
                    }
                }
            },
        )

    init {
        refreshRoleState()
        loadSignatureSettings()
        observeSingleRecipientContext()
        loadRecentContacts()
        loadSavedRecipientLists()
        observeOutgoingSendModePreferences()
        refreshCarrierGroupMmsCapability()
        if (initialScheduleUuid != null) {
            loadScheduledMessageForEdit(initialScheduleUuid)
        } else if (initialRecipients.isEmpty() && initialBody.isEmpty()) {
            restorePersistedDraft()
        }
        if (initialAttachmentUris.isNotEmpty()) {
            stageSharedAttachmentUriStrings(initialAttachmentUris)
        }
        loadSimpleCharactersPreference()
        observeCustomQuickReplies()
        observeSmsSendDelay()
        observeEnterKeySendsMessage()
        observeAskSimEveryTime()
        observeContactsChanges()
    }

    private fun observeContactsChanges() {
        viewModelScope.launch {
            contactsResolver.contactsChangeFlow.collect { generation ->
                latestContactsGeneration = generation
                if (loadedContactPickerGeneration != null && loadedContactPickerGeneration != generation) {
                    invalidateLoadedContactPickerState()
                    if (_uiState.value.showContactPickerSheet && contactsResolver.hasReadContactsPermission()) {
                        loadAllContacts()
                    }
                }
            }
        }
    }

    private fun observeAskSimEveryTime() {
        val dao = appMetadataDao ?: return
        viewModelScope.launch {
            dao
                .observeByKey(DualSimSelectionState.METADATA_KEY_ASK_SIM_EVERY_TIME)
                .flowOn(ioDispatcher)
                .catch { emit(null) }
                .collect { entity ->
                    val enabled =
                        entity?.metadataValue?.trim()?.equals("true", ignoreCase = true) == true
                    _uiState.update { current ->
                        val nextSimState =
                            current.dualSimState.withAskEveryTime(
                                enabled = enabled && !current.isEditingScheduledSms,
                                preserveExplicitSelection = current.hasManualSimSelection || current.isEditingScheduledSms,
                            )
                        current
                            .withDualSimState(nextSimState)
                            .copy(
                                askSimEveryTime = enabled,
                                showSendSimPickerSheet =
                                    if (enabled) current.showSendSimPickerSheet else false,
                                pendingSimPickerAction =
                                    if (enabled) {
                                        current.pendingSimPickerAction
                                    } else {
                                        ComposePendingSimPickerAction.SendNow
                                    },
                            )
                    }
                }
        }
    }

    private fun observeSmsSendDelay() {
        val dao = appMetadataDao ?: return
        viewModelScope.launch {
            dao
                .observeByKey(KEY_SMS_SEND_DELAY_SECONDS)
                .flowOn(ioDispatcher)
                .catch { emit(null) }
                .collect { entity ->
                    hasLoadedSmsSendDelay = true
                    val delaySeconds = parseSmsSendDelaySeconds(entity?.metadataValue)
                    _uiState.update { current ->
                        if (current.smsSendDelaySeconds == delaySeconds) {
                            current
                        } else {
                            current.copy(smsSendDelaySeconds = delaySeconds)
                        }
                    }
                }
        }
    }

    private fun observeEnterKeySendsMessage() {
        val dao = appMetadataDao ?: return
        viewModelScope.launch {
            dao
                .observeByKey(KEY_ENTER_KEY_SENDS_MESSAGE)
                .flowOn(ioDispatcher)
                .catch { emit(null) }
                .collect { entity ->
                    val enabled = parseEnterKeySendsMessage(entity?.metadataValue)
                    _uiState.update { current ->
                        if (current.enterKeySendsMessage == enabled) {
                            current
                        } else {
                            current.copy(enterKeySendsMessage = enabled)
                        }
                    }
                }
        }
    }

    private fun observeCustomQuickReplies() = quickReplyTemplatesController.observe()

    private fun observeOutgoingSendModePreferences() {
        viewModelScope.launch {
            effectiveSendModeCoordinator
                .observePreferences()
                .flowOn(ioDispatcher)
                .collect { preferences ->
                    applyOutgoingSendModePreferences(preferences)
                }
        }
    }

    private fun applyOutgoingSendModePreferences(preferences: OutgoingSendModePreferences) {
        _uiState.update { current ->
            val nextSnapshot = current.outgoingSendMode.copy(preferences = preferences)
            val nextMultiMode =
                if (hasManualMultiRecipientSendModeOverride || current.isEditingScheduledSms) {
                    current.multiRecipientSendMode
                } else {
                    nextSnapshot.effectiveDefaultMultiRecipientSendMode.toComposeMultiRecipientSendMode()
                }
            current.copy(
                outgoingSendMode = nextSnapshot,
                isCarrierGroupMmsEnabled = nextSnapshot.isCarrierGroupMmsEnabled,
                multiRecipientSendMode = nextMultiMode,
            )
        }
    }

    private fun OutgoingMultiRecipientSendMode.toComposeMultiRecipientSendMode(): MultiRecipientSendMode =
        when (this) {
            OutgoingMultiRecipientSendMode.GROUP_MMS -> MultiRecipientSendMode.GROUP_MMS
            OutgoingMultiRecipientSendMode.MASS_SMS -> MultiRecipientSendMode.MASS_SMS
        }

    private fun refreshCarrierGroupMmsCapability(subscriptionId: Int = _uiState.value.selectedSubscriptionId) {
        val effectiveSubId = OutgoingSendModeCoordinator.normalizeSubscriptionId(subscriptionId)
        viewModelScope.launch {
            val carrierConfig =
                withContext(ioDispatcher) {
                    effectiveSendModeCoordinator.resolveCarrierConfig(effectiveSubId)
                }
            _uiState.update { current ->
                val nextSnapshot =
                    current.outgoingSendMode.copy(
                        subscriptionId = effectiveSubId,
                        carrierConfig = carrierConfig,
                    )
                val nextMultiMode =
                    if (hasManualMultiRecipientSendModeOverride || current.isEditingScheduledSms) {
                        current.multiRecipientSendMode
                    } else {
                        nextSnapshot.effectiveDefaultMultiRecipientSendMode.toComposeMultiRecipientSendMode()
                    }
                current.copy(
                    outgoingSendMode = nextSnapshot,
                    isCarrierGroupMmsEnabled = nextSnapshot.isCarrierGroupMmsEnabled,
                    multiRecipientSendMode = nextMultiMode,
                )
            }
        }
    }

    fun onToggleSubjectFieldVisibility() {
        val current = _uiState.value
        if (!current.canEditSubject || current.isSendCountdownActive) return
        val isCurrentlyVisible = current.isSubjectFieldVisible || current.subject.isNotBlank()
        val hidingWithText = isCurrentlyVisible && current.subject.isNotBlank()
        val removedSubject = if (hidingWithText) current.subject else null
        _uiState.update { state ->
            val nextVisible = !isCurrentlyVisible
            state.copy(
                isSubjectFieldVisible = nextVisible,
                subject = if (nextVisible) state.subject else "",
                subjectRemovalUndoEvent =
                    removedSubject?.let { priorSubject ->
                        ComposeSubjectRemovalUndoEvent(
                            id = nextSubjectRemovalUndoId++,
                            removedSubject = priorSubject,
                        )
                    },
                statusMessage = null,
                statusText = null,
                isStatusError = false,
                lastFailedAction = null,
                isDraftSaved = false,
            )
        }
        if (hidingWithText) {
            scheduleDraftPersist()
        }
    }

    fun onUndoRemoveSubject(removedSubject: String? = null) {
        val current = _uiState.value
        if (!current.canEditSubject || current.isSendCountdownActive) return
        val subjectToRestore = removedSubject ?: current.subjectRemovalUndoEvent?.removedSubject ?: return
        if (subjectToRestore.isBlank()) {
            onConsumeSubjectRemovalUndoEvent()
            return
        }
        val restored = sanitizeMmsSubjectInput(subjectToRestore)
        _uiState.update { state ->
            state.copy(
                subject = restored,
                isSubjectFieldVisible = true,
                subjectRemovalUndoEvent = null,
                statusMessage = null,
                statusText = null,
                isStatusError = false,
                lastFailedAction = null,
                isDraftSaved = false,
            )
        }
        scheduleDraftPersist()
    }

    fun onConsumeSubjectRemovalUndoEvent(eventId: Long? = null) {
        _uiState.update { current ->
            val currentEvent = current.subjectRemovalUndoEvent
            if (currentEvent == null || (eventId != null && currentEvent.id != eventId)) {
                current
            } else {
                current.copy(subjectRemovalUndoEvent = null)
            }
        }
    }

    fun onSubjectChanged(next: String) {
        val current = _uiState.value
        if (!current.canEditSubject || current.isSendCountdownActive) return
        val sanitized = sanitizeMmsSubjectInput(next)
        _uiState.update { state ->
            state.copy(
                subject = sanitized,
                isSubjectFieldVisible = state.isSubjectFieldVisible || sanitized.isNotEmpty(),
                subjectRemovalUndoEvent = null,
                statusMessage = null,
                statusText = null,
                isStatusError = false,
                lastFailedAction = null,
                isDraftSaved = false,
            )
        }
        scheduleDraftPersist()
    }

    fun onForceSmsForLongDraftClicked() {
        if (_uiState.value.isSendCountdownActive) return
        _uiState.update { current ->
            if (!current.isLongSmsAutoMms) {
                current
            } else {
                current.copy(forceSmsForLongDraft = true)
            }
        }
    }

    fun setMultiRecipientSendMode(mode: MultiRecipientSendMode) {
        if (_uiState.value.isEditingScheduledSms || _uiState.value.isSendCountdownActive) return
        hasManualMultiRecipientSendModeOverride = true
        _uiState.update { current ->
            val effectiveMode =
                if (!current.isCarrierGroupMmsEnabled && mode == MultiRecipientSendMode.GROUP_MMS) {
                    MultiRecipientSendMode.MASS_SMS
                } else {
                    mode
                }
            current.copy(multiRecipientSendMode = effectiveMode)
        }
    }

    private fun loadSimpleCharactersPreference() {
        val dao = appMetadataDao ?: return
        viewModelScope.launch {
            val enabled =
                withContext(ioDispatcher) {
                    runCatching { dao.getByKey(KEY_SIMPLE_CHARACTERS_ENABLED)?.metadataValue }
                        .getOrNull()
                        ?.trim()
                        ?.equals("true", ignoreCase = true)
                        ?: false
                }
            if (!hasUserToggledSimpleCharacters) {
                _uiState.update { current ->
                    if (hasUserToggledSimpleCharacters) current else current.copy(simpleCharactersEnabled = enabled)
                }
            }
        }
    }

    fun setSimpleCharactersEnabled(enabled: Boolean) {
        if (_uiState.value.isSendCountdownActive) return
        hasUserToggledSimpleCharacters = true
        _uiState.update { it.copy(simpleCharactersEnabled = enabled) }
        val dao = appMetadataDao ?: return
        viewModelScope.launch {
            withContext(ioDispatcher) {
                val now = System.currentTimeMillis()
                runCatching {
                    dao.upsertValue(
                        key = KEY_SIMPLE_CHARACTERS_ENABLED,
                        value = enabled.toString(),
                        nowMillis = now,
                    )
                }
            }
        }
    }

    private fun loadRecentContacts(forceResolveContacts: Boolean = false) {
        if (boundedMessageQueryDao == null && inboxThreadSummaryDao == null) return
        if (!forceResolveContacts && (hasLoadedRecentContacts || recentContactsJob?.isActive == true)) {
            return
        }
        recentContactsJob?.cancel()
        recentContactsJob =
            viewModelScope.launch {
                val recent =
                    withContext(ioDispatcher) {
                        val candidateAddresses =
                            cachedRecentCandidateAddresses
                                ?: extractRecentCandidateAddresses().also {
                                    cachedRecentCandidateAddresses = it
                                }
                        if (candidateAddresses.isEmpty()) {
                            emptyList()
                        } else {
                            val resolvedByAddress = contactsResolver.lookupBatchByPhoneNumbers(candidateAddresses)
                            candidateAddresses.map { address ->
                                resolvedByAddress[address]
                                    ?: ContactSummary(
                                        displayName = address,
                                        phoneNumber = address,
                                    )
                            }
                        }
                    }
                hasLoadedRecentContacts = true
                _uiState.update { it.copy(recentContacts = recent) }
            }
    }

    private suspend fun loadVaultSnapshotForRecentsOrNull(): VaultMembershipSnapshot? =
        existingConversationResolver.loadVaultSnapshotOrNull()

    private suspend fun extractRecentCandidateAddresses(): List<String> {
        val vaultSnapshot = loadVaultSnapshotForRecentsOrNull() ?: return emptyList()
        val boundedDao = boundedMessageQueryDao
        if (boundedDao != null) {
            return extractRecentCandidateAddressesBounded(boundedDao, vaultSnapshot)
        }
        val fallbackDao = inboxThreadSummaryDao ?: return emptyList()
        val threads =
            cachedFallbackInboxSummaries
                ?: runCatching { fallbackDao.getAll() }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(emptyList())
                    .also { cachedFallbackInboxSummaries = it }
        val extracted = ArrayList<String>(COMPOSE_RECENT_CONTACTS_LIMIT)
        val seenKeys = HashSet<String>(COMPOSE_RECENT_CONTACTS_LIMIT)
        appendRecentCandidateAddresses(threads, extracted, seenKeys, vaultSnapshot)
        return extracted
    }

    private suspend fun extractRecentCandidateAddressesBounded(
        dao: BoundedMessageQueryDao,
        vaultSnapshot: VaultMembershipSnapshot,
    ): List<String> {
        val extracted = ArrayList<String>(COMPOSE_RECENT_CONTACTS_LIMIT)
        val seenKeys = HashSet<String>(COMPOSE_RECENT_CONTACTS_LIMIT)
        var cursorTimestamp: Long? = null
        var cursorThreadKey = ""
        repeat(COMPOSE_RECENT_CONTACTS_MAX_PAGES) {
            val page =
                runCatching {
                    dao.getInboxThreadSummariesPage(
                        cursorTimestampEpochMs = cursorTimestamp,
                        cursorThreadKey = cursorThreadKey,
                        limit = COMPOSE_RECENT_CONTACTS_PAGE_SIZE,
                    )
                }.onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(emptyList())
            if (page.isEmpty()) return extracted
            appendRecentCandidateAddresses(page, extracted, seenKeys, vaultSnapshot)
            if (extracted.size >= COMPOSE_RECENT_CONTACTS_LIMIT || page.size < COMPOSE_RECENT_CONTACTS_PAGE_SIZE) {
                return extracted
            }
            val last = page.last()
            cursorTimestamp = last.timestampEpochMs
            cursorThreadKey = last.threadKey
        }
        return extracted
    }

    private fun appendRecentCandidateAddresses(
        threads: List<InboxThreadSummaryEntity>,
        extracted: MutableList<String>,
        seenKeys: MutableSet<String>,
        vaultSnapshot: VaultMembershipSnapshot,
    ) {
        for (thread in threads) {
            if (thread.isOtp) continue
            val address = thread.senderAddress.trim()
            if (!AndroidContactsResolver.isPhoneLookupCandidate(address)) continue
            if (vaultSnapshot.isVaulted(threadId = thread.threadId, address = address)) continue
            val normalizedKey = ComposeRecipientChipHelpers.normalizeKey(address)
            if (seenKeys.add(normalizedKey)) {
                extracted += address
                if (extracted.size >= COMPOSE_RECENT_CONTACTS_LIMIT) return
            }
        }
    }

    private fun loadSignatureSettings() {
        val dao = appMetadataDao ?: return
        viewModelScope.launch {
            val loaded =
                withContext(ioDispatcher) {
                    SmsSignatureResolver.loadSignatureSettings(
                        subscriptionIds = _uiState.value.availableSims.map { it.subscriptionId },
                        readMetadata = { key -> dao.getByKey(key)?.metadataValue },
                    )
                }
            _uiState.update { current ->
                current.copy(
                    isSignatureEnabled =
                        if (current.isEditingScheduledSms) {
                            current.isSignatureEnabled
                        } else {
                            loaded.isEnabled
                        },
                    globalSignature = if (current.globalSignature.isEmpty()) loaded.globalSignature else current.globalSignature,
                    perSimSignatures = mergePersistedPerSimSignatures(current.perSimSignatures, loaded.perSimSignatures),
                )
            }
        }
    }

    private data class SingleRecipientLookupTarget(
        val recipient: String?,
        val displayName: String?,
        val allowExistingConversationJump: Boolean,
        val debounceRequired: Boolean,
    )

    private fun ComposeUiState.toSingleRecipientLookupTarget(): SingleRecipientLookupTarget {
        if (isEditingScheduledSms) {
            return SingleRecipientLookupTarget(
                recipient = null,
                displayName = null,
                allowExistingConversationJump = false,
                debounceRequired = false,
            )
        }
        val recipients = parsedRecipients
        if (recipients.size != 1) {
            return SingleRecipientLookupTarget(
                recipient = null,
                displayName = null,
                allowExistingConversationJump = false,
                debounceRequired = false,
            )
        }
        val candidate = recipients.single().trim()
        if (!ComposeRecipientValidator.isValidRecipient(candidate)) {
            return SingleRecipientLookupTarget(
                recipient = null,
                displayName = null,
                allowExistingConversationJump = false,
                debounceRequired = false,
            )
        }
        val singleChip = selectedRecipients.singleOrNull()
        val isConfirmedChip = singleChip != null && singleChip.phoneNumber.trim() == candidate
        val allowJump =
            !isSendCountdownActive &&
                !sentSuccessfully &&
                (
                    (isConfirmedChip && recipientQuery.isBlank()) ||
                        selectedRecipients.isEmpty()
                )
        return SingleRecipientLookupTarget(
            recipient = candidate,
            displayName = if (isConfirmedChip) singleChip.displayName else null,
            allowExistingConversationJump = allowJump,
            debounceRequired = !isConfirmedChip,
        )
    }

    private fun observeSingleRecipientContext() {
        val dao = appMetadataDao
        val canResolveExistingConversation = hasExistingConversationSource()
        if (dao == null && !canResolveExistingConversation) return
        viewModelScope.launch {
            _uiState
                .map { state -> state.toSingleRecipientLookupTarget() }
                .distinctUntilChanged()
                .collectLatest { target ->
                    val (resolvedOverride, resolvedConversation) =
                        resolveSingleRecipientContext(
                            target = target,
                            dao = dao,
                            canResolveExistingConversation = canResolveExistingConversation,
                        )
                    applySingleRecipientContext(
                        hasMetadataDao = dao != null,
                        canResolveExistingConversation = canResolveExistingConversation,
                        resolvedOverride = resolvedOverride,
                        resolvedConversation = resolvedConversation,
                    )
                }
        }
    }

    private fun hasExistingConversationSource(): Boolean =
        boundedMessageQueryDao != null ||
            inboxThreadSummaryDao != null ||
            telephonyThreadRepository != null

    private suspend fun resolveSingleRecipientContext(
        target: SingleRecipientLookupTarget,
        dao: AppMetadataDao?,
        canResolveExistingConversation: Boolean,
    ): Pair<ConversationSignatureOverride, ComposeExistingConversationTarget?> {
        val recipient = target.recipient ?: return ConversationSignatureOverride.Inherit to null
        if (target.debounceRequired && recipientSignatureDebounceMs > 0L) {
            delay(recipientSignatureDebounceMs)
        }
        return withContext(ioDispatcher) {
            val needsTelephonyThreadId =
                dao != null ||
                    (
                        target.allowExistingConversationJump &&
                            boundedMessageQueryDao == null &&
                            inboxThreadSummaryDao == null
                    )
            val providerThreadId =
                if (needsTelephonyThreadId) {
                    findExistingProviderThreadIdOrNull(recipient)
                } else {
                    null
                }
            val signatureOverride =
                if (dao != null) {
                    resolveConversationSignatureOverrideForRecipient(
                        recipient = recipient,
                        dao = dao,
                        preResolvedThreadId = providerThreadId,
                        hasPreResolvedThreadId = true,
                    )
                } else {
                    ConversationSignatureOverride.Inherit
                }
            val existingConversation =
                if (canResolveExistingConversation && target.allowExistingConversationJump) {
                    existingConversationResolver.resolveExistingConversation(
                        recipient = recipient,
                        displayName = target.displayName,
                        preResolvedThreadId = providerThreadId,
                        hasPreResolvedThreadId = needsTelephonyThreadId,
                        cachedInboxSummaries = cachedFallbackInboxSummaries,
                    )
                } else {
                    null
                }
            signatureOverride to existingConversation
        }
    }

    private suspend fun findExistingProviderThreadIdOrNull(recipient: String): Long? =
        runCatching { telephonyThreadRepository?.findExistingThreadId(recipient) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()
            ?.takeIf { it > 0L }

    private fun applySingleRecipientContext(
        hasMetadataDao: Boolean,
        canResolveExistingConversation: Boolean,
        resolvedOverride: ConversationSignatureOverride,
        resolvedConversation: ComposeExistingConversationTarget?,
    ) {
        var signatureUpdated = false
        _uiState.update { current ->
            val nextOverride = if (hasMetadataDao) resolvedOverride else current.conversationSignatureOverride
            val nextConversation =
                if (canResolveExistingConversation) {
                    resolvedConversation
                } else {
                    current.existingConversationTarget
                }
            if (current.conversationSignatureOverride == nextOverride &&
                current.existingConversationTarget == nextConversation
            ) {
                current
            } else {
                signatureUpdated = current.conversationSignatureOverride != nextOverride
                current.copy(
                    conversationSignatureOverride = nextOverride,
                    existingConversationTarget = nextConversation,
                )
            }
        }
        if (signatureUpdated) {
            recalculateMmsBudget()
        }
    }

    private suspend fun resolveConversationSignatureOverrideForRecipient(
        recipient: String,
        dao: AppMetadataDao,
        preResolvedThreadId: Long? = null,
        hasPreResolvedThreadId: Boolean = false,
    ): ConversationSignatureOverride {
        val trimmed = recipient.trim()
        if (trimmed.isEmpty()) return ConversationSignatureOverride.Inherit
        val threadId =
            if (hasPreResolvedThreadId) {
                preResolvedThreadId?.takeIf { it > 0L }
            } else {
                runCatching { telephonyThreadRepository?.findExistingThreadId(trimmed) }
                    .onFailure { throwable -> if (throwable is CancellationException) throw throwable }
                    .getOrNull()
                    ?.takeIf { it > 0L }
            }
        val candidateKeys = buildRecipientSignatureCandidateKeys(threadId = threadId, recipient = trimmed)
        if (candidateKeys.isEmpty()) return ConversationSignatureOverride.Inherit
        val metadataKeys = candidateKeys.map(SmsSignatureResolver::threadSignatureKey)
        val valuesByKey =
            runCatching {
                dao
                    .getByKeys(metadataKeys)
                    .associateBy({ it.metadataKey }, { it.metadataValue })
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }.getOrDefault(emptyMap())
        val rawValue = metadataKeys.firstNotNullOfOrNull { key -> valuesByKey[key]?.takeIf { it.isNotBlank() } }
        return SmsSignatureResolver.parseConversationOverride(rawValue)
    }

    private fun buildRecipientSignatureCandidateKeys(
        threadId: Long?,
        recipient: String,
    ): List<String> =
        buildList {
            if (threadId != null && threadId > 0L) {
                add("thread:$threadId")
            }
            val lower = recipient.lowercase(Locale.ROOT)
            if (lower.isNotEmpty()) {
                add("sender:$lower")
            }
            val normalized = SenderAddressNormalizer.DEFAULT.normalize(recipient)
            if (normalized.isNotEmpty() && "sender:$normalized" !in this) {
                add("sender:$normalized")
            }
        }

    private fun loadPerSimSignaturesForSims(sims: List<ActiveSimSlot>) {
        val dao = appMetadataDao ?: return
        val existing = _uiState.value.perSimSignatures
        val subIdsToLoad =
            sims
                .map { it.subscriptionId }
                .distinct()
                .filter { it !in overriddenPerSimSignatureIds && it !in existing }
        if (subIdsToLoad.isEmpty()) return
        viewModelScope.launch {
            val loadedSimSigs =
                withContext(ioDispatcher) {
                    SmsSignatureResolver.loadPerSimSignatures(
                        subscriptionIds = subIdsToLoad,
                        readMetadata = { key -> dao.getByKey(key)?.metadataValue },
                    )
                }
            if (loadedSimSigs.isEmpty()) return@launch
            var updatedAny = false
            _uiState.update { current ->
                val merged = mergePersistedPerSimSignatures(current.perSimSignatures, loadedSimSigs)
                if (merged == current.perSimSignatures) {
                    current
                } else {
                    updatedAny = true
                    current.copy(perSimSignatures = merged)
                }
            }
            if (updatedAny) {
                recalculateMmsBudget()
            }
        }
    }

    private fun mergePersistedPerSimSignatures(
        current: Map<Int, String>,
        persisted: Map<Int, String>,
    ): Map<Int, String> =
        com.mysmsapp.privatesms.feature.compose.mergePersistedPerSimSignatures(
            current = current,
            persisted = persisted,
            overriddenSubscriptionIds = overriddenPerSimSignatureIds,
        )

    private fun canRestorePersistedDraft(current: ComposeUiState): Boolean {
        val hasText = current.recipients.isNotEmpty() || current.body.isNotEmpty() || current.subject.isNotEmpty()
        val hasAttachments = current.pendingAttachments.isNotEmpty()
        return !hasText && !hasAttachments && !current.isEditingScheduledSms
    }

    private fun restorePersistedDraft() {
        viewModelScope.launch {
            val restored = draftStorage.restore() ?: return@launch
            var restoredAttachments = false
            _uiState.update { current ->
                if (canRestorePersistedDraft(current)) {
                    restoredAttachments = restored.attachments.isNotEmpty()
                    val restoredChips = ComposeRecipientChipHelpers.parseChipsFromString(restored.recipients)
                    current.copy(
                        recipients = restored.recipients,
                        selectedRecipients = restoredChips,
                        recipientQuery = "",
                        body = restored.body,
                        subject = restored.subject,
                        isSubjectFieldVisible = restored.subject.isNotBlank(),
                        pendingAttachments = restored.attachments,
                        isDraftSaved = true,
                    )
                } else {
                    current
                }
            }
            if (restoredAttachments) {
                recalculateMmsBudget()
            }
        }
    }

    private fun buildInitialUiState(): ComposeUiState =
        ComposeViewModelHelpers.buildInitialUiState(
            capabilitySnapshot = effectiveCapabilityCoordinator.snapshot.value,
            contactsResolver = contactsResolver,
            initialRecipients = initialRecipients,
            initialBody = initialBody,
            initialScheduleUuid = initialScheduleUuid,
            initialOpenScheduleSheet = initialOpenScheduleSheet,
        )

    private fun loadScheduledMessageForEdit(scheduleUuid: String) {
        val dao = scheduledMessageLedgerDao ?: return
        viewModelScope.launch {
            val vaultGuard =
                ScheduledMessageVaultGuard(
                    ledgerDao = dao,
                    vaultAuthSessionManager = vaultAuthSessionManager,
                    vaultTrashDao = null,
                    ioDispatcher = ioDispatcher,
                    vaultMembershipResolver = vaultMembershipResolver,
                )
            val isBlockedByVaultLock =
                if (vaultGuard.isVaultLocked()) {
                    runCatching { vaultGuard.isScheduleUuidVaulted(scheduleUuid) }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrDefault(true)
                } else {
                    false
                }
            if (isBlockedByVaultLock) {
                _uiState.update { current ->
                    current.copy(
                        recipients = "",
                        selectedRecipients = emptyList(),
                        recipientQuery = "",
                        body = "",
                        subject = "",
                        isSubjectFieldVisible = false,
                        pendingAttachments = emptyList(),
                        scheduledMmsAttachments = emptyList(),
                        editingScheduleUuid = null,
                        isEditingScheduledMms = false,
                        showScheduleSheet = false,
                        statusMessage = null,
                        statusText = ComposeUiText.Resource(R.string.compose_schedule_load_unavailable_error),
                        isStatusError = true,
                        lastFailedAction = null,
                    )
                }
                return@launch
            }
            val loaded =
                withContext(ioDispatcher) {
                    dao.getWithParts(scheduleUuid)
                } ?: return@launch
            _uiState.update { current ->
                ComposeScheduledEditHelpers.hydrateScheduledMessage(current, loaded)
            }
        }
    }

    fun buildRequestSmsRoleIntent(): Intent = smsRoleController.createRequestSmsRoleIntent()

    fun onDefaultSmsRoleRequestUnavailable() {
        refreshRoleState()
        _uiState.update { current ->
            current.copy(
                statusMessage = null,
                statusText = ComposeUiText.Resource(R.string.compose_default_sms_role_unavailable),
                isStatusError = true,
                lastFailedAction = null,
            )
        }
    }

    fun onRetryStatusAction() {
        when (_uiState.value.lastFailedAction) {
            ComposeRetryAction.SEND -> onSendClicked()
            ComposeRetryAction.SCHEDULE -> onConfirmScheduleClicked()
            null -> Unit
        }
    }

    fun applyDraft(
        recipients: String,
        body: String,
        attachmentUris: List<String> = emptyList(),
    ) {
        val parsedChips = ComposeRecipientChipHelpers.parseChipsFromString(recipients)
        _uiState.update {
            it.copy(
                recipients = recipients,
                selectedRecipients = parsedChips,
                recipientQuery = "",
                body = body,
                forceSmsForLongDraft = false,
                sentSuccessfully = false,
                scheduledSuccessfully = false,
                statusMessage = null,
                statusText = null,
                isStatusError = false,
                lastFailedAction = null,
            )
        }
        if (attachmentUris.isNotEmpty()) {
            stageSharedAttachmentUriStrings(attachmentUris)
        }
    }

    fun setGlobalSignature(signature: String) {
        if (_uiState.value.isSendCountdownActive) return
        _uiState.update { it.copy(globalSignature = signature.trim()) }
        recalculateMmsBudget()
    }

    fun setPerSimSignature(
        subscriptionId: Int,
        signature: String,
    ) {
        if (_uiState.value.isSendCountdownActive) return
        _uiState.update { current ->
            current.copy(
                perSimSignatures =
                    applyPerSimSignatureOverride(
                        current = current.perSimSignatures,
                        overriddenSubscriptionIds = overriddenPerSimSignatureIds,
                        subscriptionId = subscriptionId,
                        signature = signature,
                    ),
            )
        }
        recalculateMmsBudget()
    }

    fun setSignatureEnabled(enabled: Boolean) {
        if (_uiState.value.isSendCountdownActive) return
        _uiState.update { it.copy(isSignatureHiddenForSession = !enabled) }
        recalculateMmsBudget()
    }

    fun onInsertQuickReplyTemplate(template: String) {
        if (_uiState.value.isSendCountdownActive) return
        val nextBody = QuickReplyDefaults.insertTemplate(_uiState.value.body, template)
        onBodyChanged(nextBody)
    }

    fun onAddQuickReplyTemplate(rawText: String) = quickReplyTemplatesController.addTemplate(rawText)

    fun onEditQuickReplyTemplate(
        index: Int,
        newText: String,
    ) = quickReplyTemplatesController.editTemplate(index = index, newText = newText)

    fun onDeleteQuickReplyTemplate(index: Int) = quickReplyTemplatesController.deleteTemplate(index)

    fun onReorderQuickReplyTemplate(
        fromIndex: Int,
        toIndex: Int,
    ) = quickReplyTemplatesController.reorderTemplate(fromIndex = fromIndex, toIndex = toIndex)

    fun onResetQuickReplyTemplatesToDefaults() = quickReplyTemplatesController.resetToDefaults()

    fun onRetryQuickReplyMutation() = quickReplyTemplatesController.retryLastFailedMutation()

    fun onDismissQuickReplyError() {
        quickReplyTemplatesController.clearLastFailedMutation()
        _uiState.update { current ->
            if (current.quickReplyErrorEvent == null) {
                current
            } else {
                current.copy(quickReplyErrorEvent = null)
            }
        }
    }

    fun onVoiceTypingTextRecognized(spokenText: String) {
        if (_uiState.value.isSendCountdownActive) return
        val nextBody = VoiceTypingSupport.appendSpokenText(_uiState.value.body, spokenText)
        _uiState.update { it.copy(voiceTypingHintMessage = null) }
        onBodyChanged(nextBody)
    }

    fun onVoiceTypingUnavailable(hintMessage: String) {
        _uiState.update { it.copy(voiceTypingHintMessage = hintMessage) }
    }

    fun dismissVoiceTypingHint() {
        _uiState.update { it.copy(voiceTypingHintMessage = null) }
    }

    fun dismissAttachmentValidationError() {
        _uiState.update { it.copy(attachmentValidationError = null, attachmentValidationErrorText = null) }
    }

    fun onAttachContactVCardError(message: String) {
        val trimmed = message.trim()
        if (trimmed.isEmpty()) return
        _uiState.update {
            it.copy(
                attachmentValidationError = null,
                attachmentValidationErrorText = ComposeUiText.Plain(trimmed),
            )
        }
    }

    fun refreshRoleState() {
        viewModelScope.launch {
            val snapshot = effectiveCapabilityCoordinator.refresh()
            applyCapabilitySnapshot(snapshot)
        }
    }

    private fun applyCapabilitySnapshot(snapshot: SystemCapabilitySnapshot) {
        val hasPerm = snapshot.hasReadPhoneStatePermission
        val sims = if (hasPerm) snapshot.availableSims else emptyList()
        val previouslyHadContactsPerm = _uiState.value.hasReadContactsPermission
        val hasContactsPerm = contactsResolver.hasReadContactsPermission()
        if (hasContactsPerm && !previouslyHadContactsPerm) {
            contactsResolver.clearCache()
        }
        _uiState.update { current ->
            val nextSimState = current.dualSimState.refresh(hasPerm, sims)
            current
                .withDualSimState(nextSimState)
                .copy(
                    isSmsRoleHeld = snapshot.isSmsRoleHeld,
                    canScheduleExactAlarms = snapshot.canScheduleExactAlarms,
                    hasReadContactsPermission = hasContactsPerm,
                    contactsPermissionDeniedOnce =
                        if (hasContactsPerm) false else current.contactsPermissionDeniedOnce,
                )
        }
        if (sims.isNotEmpty()) {
            loadPerSimSignaturesForSims(sims)
        }
        refreshCarrierGroupMmsCapability(_uiState.value.selectedSubscriptionId)
        if (hasContactsPerm && !previouslyHadContactsPerm) {
            loadRecentContacts(forceResolveContacts = true)
            refreshContactSuggestions(_uiState.value.effectiveRecipientQuery)
            if (_uiState.value.showRecipientGroupsSheet) {
                loadContactLabels()
            }
            if (_uiState.value.showContactPickerSheet) {
                loadAllContacts()
            }
        }
    }

    fun onSelectSim(subscriptionId: Int) {
        if (_uiState.value.isSendCountdownActive) return
        _uiState.update {
            it
                .withDualSimState(it.dualSimState.selectSim(subscriptionId))
                .copy(
                    hasManualSimSelection = true,
                    showSendSimPickerSheet = false,
                    pendingSimPickerAction = ComposePendingSimPickerAction.SendNow,
                )
        }
        refreshCarrierGroupMmsCapability(subscriptionId)
        recalculateMmsBudget()
    }

    fun onDismissSendSimPickerSheet() {
        _uiState.update {
            it.copy(
                showSendSimPickerSheet = false,
                pendingSimPickerAction = ComposePendingSimPickerAction.SendNow,
            )
        }
    }

    fun onSendSimSelected(
        subscriptionId: Int,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        val current = _uiState.value
        if (current.isSendCountdownActive || current.isSending) return
        if (current.availableSims.none { it.subscriptionId == subscriptionId }) {
            _uiState.update {
                it.copy(
                    showSendSimPickerSheet = false,
                    pendingSimPickerAction = ComposePendingSimPickerAction.SendNow,
                )
            }
            return
        }
        val pendingAction = current.pendingSimPickerAction
        val updatedSnapshot =
            _uiState.updateAndGet { state ->
                state
                    .withDualSimState(state.dualSimState.selectSim(subscriptionId))
                    .copy(
                        hasManualSimSelection = true,
                        showSendSimPickerSheet = false,
                        pendingSimPickerAction = ComposePendingSimPickerAction.SendNow,
                    )
            }
        refreshCarrierGroupMmsCapability(subscriptionId)
        recalculateMmsBudget()
        if (pendingAction is ComposePendingSimPickerAction.Schedule) {
            validateAndDispatchSchedule(
                snapshot = _uiState.value,
                nowEpochMillis = nowEpochMillis,
                scheduledEpochMillis = pendingAction.scheduledEpochMillis,
                validateRecipients = false,
                promptForSimIfNeeded = false,
                reopenScheduleSheetOnPastTime = true,
            )
            return
        }
        val recipientList = updatedSnapshot.parsedRecipients
        if (isSendDispatchBlocked(updatedSnapshot, recipientList)) return
        if (updatedSnapshot.isMmsMode) {
            dispatchMmsOrFallbackSms(updatedSnapshot, recipientList)
            return
        }
        sendSms(updatedSnapshot, recipientList)
    }

    fun onRequestSimPermissionRationale() {
        _uiState.update { it.withDualSimState(it.dualSimState.requestPermissionRationale()) }
    }

    fun dismissSimPermissionRationale() {
        _uiState.update { it.withDualSimState(it.dualSimState.dismissPermissionRationale()) }
    }

    fun onSimPermissionResult(granted: Boolean) {
        if (granted) {
            _uiState.update { it.withDualSimState(it.dualSimState.dismissPermissionRationale()) }
            refreshRoleState()
        } else {
            _uiState.update {
                it.withDualSimState(it.dualSimState.onPermissionResult(granted = false))
            }
        }
    }

    fun onRecipientsChanged(next: String) {
        if (_uiState.value.isEditingScheduledSms || _uiState.value.isSendCountdownActive) return
        val hasDelimiters = next.indexOfAny(charArrayOf(',', ';', '\n')) >= 0
        val (nextChips, nextQuery) =
            if (hasDelimiters) {
                ComposeRecipientChipHelpers.applyQueryInput(emptyList(), next)
            } else {
                emptyList<SelectedRecipientChip>() to next
            }
        _uiState.update {
            it.copy(
                recipients = next,
                selectedRecipients = nextChips,
                recipientQuery = nextQuery,
                recipientValidationError = null,
                recipientValidationErrorText = null,
                statusMessage = null,
                statusText = null,
                isStatusError = false,
                lastFailedAction = null,
                isDraftSaved = false,
            )
        }
        refreshContactSuggestions(nextQuery)
        scheduleDraftPersist()
    }

    fun onRecipientQueryChanged(query: String) {
        if (_uiState.value.isEditingScheduledSms || _uiState.value.isSendCountdownActive) return
        var activeQuery = query
        _uiState.update { current ->
            val (nextChips, nextQuery) =
                ComposeRecipientChipHelpers.applyQueryInput(current.selectedRecipients, query)
            activeQuery = nextQuery
            current.copy(
                selectedRecipients = nextChips,
                recipientQuery = nextQuery,
                recipients = ComposeRecipientChipHelpers.formatRecipientsString(nextChips, nextQuery),
                recipientValidationError = null,
                recipientValidationErrorText = null,
                statusMessage = null,
                statusText = null,
                isStatusError = false,
                lastFailedAction = null,
                isDraftSaved = false,
            )
        }
        refreshContactSuggestions(activeQuery)
        scheduleDraftPersist()
    }

    fun onCommitRecipientQuery() {
        if (_uiState.value.isEditingScheduledSms || _uiState.value.isSendCountdownActive) return
        val pending = _uiState.value.recipientQuery.trim()
        if (pending.isEmpty()) return
        _uiState.update { current ->
            val nextChips =
                ComposeRecipientChipHelpers.addChipIfAbsent(
                    current.selectedRecipients,
                    SelectedRecipientChip(phoneNumber = pending),
                )
            current.copy(
                selectedRecipients = nextChips,
                recipientQuery = "",
                recipients = ComposeRecipientChipHelpers.formatRecipientsString(nextChips, ""),
                contactSuggestions = emptyList(),
                recipientValidationError = null,
                recipientValidationErrorText = null,
                statusMessage = null,
                statusText = null,
                isDraftSaved = false,
            )
        }
        scheduleDraftPersist()
    }

    fun onRemoveRecipientChip(phoneNumber: String) {
        if (_uiState.value.isEditingScheduledSms || _uiState.value.isSendCountdownActive) return
        _uiState.update { current ->
            val nextChips = ComposeRecipientChipHelpers.removeChip(current.selectedRecipients, phoneNumber)
            current.copy(
                selectedRecipients = nextChips,
                recipients = ComposeRecipientChipHelpers.formatRecipientsString(nextChips, current.recipientQuery),
                recipientValidationError = null,
                recipientValidationErrorText = null,
                statusMessage = null,
                statusText = null,
                isDraftSaved = false,
            )
        }
        scheduleDraftPersist()
    }

    private fun commitPendingRecipientQueryIfPresent(): ComposeUiState =
        _uiState.updateAndGet { current ->
            val pending = current.recipientQuery.trim()
            if (pending.isEmpty() || current.isEditingScheduledSms) {
                current
            } else {
                val nextChips =
                    ComposeRecipientChipHelpers.addChipIfAbsent(
                        current.selectedRecipients,
                        SelectedRecipientChip(phoneNumber = pending),
                    )
                current.copy(
                    selectedRecipients = nextChips,
                    recipientQuery = "",
                    recipients = ComposeRecipientChipHelpers.formatRecipientsString(nextChips, ""),
                    contactSuggestions = emptyList(),
                )
            }
        }

    fun onRequestContactsPermissionRationale() {
        _uiState.update { it.copy(showContactsPermissionRationale = true) }
    }

    fun dismissContactsPermissionRationale() {
        _uiState.update { it.copy(showContactsPermissionRationale = false) }
    }

    fun onContactsPermissionResult(granted: Boolean) {
        if (granted) {
            contactsResolver.clearCache()
        }
        invalidateLoadedContactPickerState()
        _uiState.update { current ->
            if (granted) {
                current.copy(
                    showContactsPermissionRationale = false,
                    hasReadContactsPermission = true,
                    contactsPermissionDeniedOnce = false,
                )
            } else {
                clearContactPickerState(
                    current.copy(
                        showContactsPermissionRationale = false,
                        hasReadContactsPermission = false,
                        contactsPermissionDeniedOnce = true,
                        contactSuggestions = emptyList(),
                        contactLabels = emptyList(),
                        isLoadingContactLabels = false,
                    ),
                )
            }
        }
        if (granted) {
            loadRecentContacts(forceResolveContacts = true)
            refreshContactSuggestions(_uiState.value.effectiveRecipientQuery)
            if (_uiState.value.showRecipientGroupsSheet) {
                loadContactLabels()
            }
            if (_uiState.value.showContactPickerSheet) {
                loadAllContacts()
            }
        }
    }

    private fun clearContactPickerState(
        state: ComposeUiState,
        clearLoadedContacts: Boolean = true,
    ): ComposeUiState =
        state.copy(
            showContactPickerSheet = false,
            isLoadingAllContacts = false,
            allContacts = if (clearLoadedContacts) emptyList() else state.allContacts,
            contactPickerSearchQuery = "",
            filteredContactPickerGroups = if (clearLoadedContacts) emptyList() else cachedContactPickerGroups,
            preExpandedContactGroupIds = emptySet(),
            contactPickerDraftSelection = emptyMap(),
            contactPickerExpandedGroupIds = emptySet(),
        )

    fun onOpenContactPickerSheet() {
        val current = _uiState.value
        if (current.isEditingScheduledSms || current.isSendCountdownActive) return
        if (!contactsResolver.hasReadContactsPermission()) {
            invalidateLoadedContactPickerState()
            _uiState.update {
                it.copy(
                    hasReadContactsPermission = false,
                    showContactsPermissionRationale = true,
                    showContactPickerSheet = false,
                    isLoadingAllContacts = false,
                    allContacts = emptyList(),
                    contactPickerSearchQuery = "",
                    filteredContactPickerGroups = emptyList(),
                    preExpandedContactGroupIds = emptySet(),
                    contactPickerDraftSelection = emptyMap(),
                    contactPickerExpandedGroupIds = emptySet(),
                )
            }
            return
        }
        contactPickerFilterJob?.cancel()
        val initialDraftSelection = MultiSelectContactPickerHelpers.buildInitialSelectionMap(current.selectedRecipients)
        val hasFreshLoadedContacts = loadedContactPickerGeneration == latestContactsGeneration
        if (hasFreshLoadedContacts) {
            val preExpanded = computePreExpandedGroupIds(current.selectedRecipients)
            _uiState.update {
                it.copy(
                    hasReadContactsPermission = true,
                    showContactPickerSheet = true,
                    isLoadingAllContacts = false,
                    contactPickerSearchQuery = "",
                    filteredContactPickerGroups = cachedContactPickerGroups,
                    preExpandedContactGroupIds = preExpanded,
                    contactPickerDraftSelection = initialDraftSelection,
                    contactPickerExpandedGroupIds = preExpanded,
                )
            }
            return
        }
        _uiState.update {
            it.copy(
                hasReadContactsPermission = true,
                showContactPickerSheet = true,
                contactPickerSearchQuery = "",
                preExpandedContactGroupIds = emptySet(),
                contactPickerDraftSelection = initialDraftSelection,
                contactPickerExpandedGroupIds = emptySet(),
            )
        }
        loadAllContacts()
    }

    fun onDismissContactPickerSheet() {
        allContactsJob?.cancel()
        contactPickerFilterJob?.cancel()
        _uiState.update {
            it.copy(
                showContactPickerSheet = false,
                isLoadingAllContacts = false,
                contactPickerSearchQuery = "",
                filteredContactPickerGroups = cachedContactPickerGroups,
                preExpandedContactGroupIds = emptySet(),
                contactPickerDraftSelection = emptyMap(),
                contactPickerExpandedGroupIds = emptySet(),
            )
        }
    }

    fun onToggleContactPickerSelection(contact: ContactSummary) {
        _uiState.update { current ->
            if (!current.showContactPickerSheet) return@update current
            current.copy(
                contactPickerDraftSelection =
                    MultiSelectContactPickerHelpers.toggleContactSelection(
                        current = current.contactPickerDraftSelection,
                        contact = contact,
                    ),
            )
        }
    }

    fun onToggleContactPickerGroupExpanded(groupId: String) {
        _uiState.update { current ->
            if (!current.showContactPickerSheet) return@update current
            val nextExpanded =
                if (groupId in current.contactPickerExpandedGroupIds) {
                    current.contactPickerExpandedGroupIds - groupId
                } else {
                    current.contactPickerExpandedGroupIds + groupId
                }
            current.copy(contactPickerExpandedGroupIds = nextExpanded)
        }
    }

    fun onContactPickerSearchQueryChanged(query: String) {
        _uiState.update { current ->
            if (current.contactPickerSearchQuery == query) {
                current
            } else {
                current.copy(contactPickerSearchQuery = query)
            }
        }
        contactPickerFilterJob?.cancel()
        if (query.isBlank()) {
            _uiState.update { it.copy(filteredContactPickerGroups = cachedContactPickerGroups) }
            return
        }
        val sourceGroups = cachedContactPickerGroups
        contactPickerFilterJob =
            viewModelScope.launch {
                if (contactPickerSearchDebounceMs > 0L) {
                    delay(contactPickerSearchDebounceMs)
                }
                val filtered =
                    withContext(ioDispatcher) {
                        MultiSelectContactPickerHelpers.filterContactGroups(sourceGroups, query)
                    }
                _uiState.update { current ->
                    if (current.contactPickerSearchQuery == query) {
                        current.copy(filteredContactPickerGroups = filtered)
                    } else {
                        current
                    }
                }
            }
    }

    fun onApplyMultiSelectContacts(selectedChips: List<SelectedRecipientChip>) {
        val currentState = _uiState.value
        if (currentState.isEditingScheduledSms || currentState.isSendCountdownActive) return
        contactSearchJob?.cancel()
        allContactsJob?.cancel()
        contactPickerFilterJob?.cancel()
        val mergedChips = ComposeRecipientChipHelpers.mergeSelectedChips(selectedChips)
        _uiState.update { current ->
            current.copy(
                selectedRecipients = mergedChips,
                recipientQuery = "",
                recipients = ComposeRecipientChipHelpers.formatRecipientsString(mergedChips, ""),
                contactSuggestions = emptyList(),
                showContactPickerSheet = false,
                isLoadingAllContacts = false,
                contactPickerSearchQuery = "",
                filteredContactPickerGroups = cachedContactPickerGroups,
                preExpandedContactGroupIds = emptySet(),
                contactPickerDraftSelection = emptyMap(),
                contactPickerExpandedGroupIds = emptySet(),
                recipientValidationError = null,
                recipientValidationErrorText = null,
                statusMessage = null,
                statusText = null,
                isStatusError = false,
                lastFailedAction = null,
                isDraftSaved = false,
            )
        }
        scheduleDraftPersist()
        recalculateMmsBudget()
    }

    private fun invalidateLoadedContactPickerState() {
        loadedContactPickerGeneration = null
        cachedContactPickerGroups = emptyList()
        multiNumberGroupIdsByPhoneKey = emptyMap()
        contactPickerFilterJob?.cancel()
    }

    private fun computePreExpandedGroupIds(selectedRecipients: List<SelectedRecipientChip>): Set<String> {
        if (selectedRecipients.isEmpty() || multiNumberGroupIdsByPhoneKey.isEmpty()) return emptySet()
        val expanded = HashSet<String>()
        for (chip in selectedRecipients) {
            val number = chip.phoneNumber.trim()
            if (number.isEmpty()) continue
            val normalizedKey = ComposeRecipientChipHelpers.normalizeKey(number)
            multiNumberGroupIdsByPhoneKey[normalizedKey]?.let { expanded.addAll(it) }
        }
        return expanded
    }

    private fun loadAllContacts() {
        allContactsJob?.cancel()
        if (!contactsResolver.hasReadContactsPermission()) {
            invalidateLoadedContactPickerState()
            _uiState.update {
                clearContactPickerState(it.copy(hasReadContactsPermission = false))
            }
            return
        }
        val targetGeneration = latestContactsGeneration
        val activeQuery = _uiState.value.contactPickerSearchQuery
        _uiState.update { it.copy(isLoadingAllContacts = true) }
        allContactsJob =
            viewModelScope.launch {
                val loadResult =
                    withContext(ioDispatcher) {
                        val loadedContacts = contactsResolver.listAllContacts()
                        val groupedContacts = MultiSelectContactPickerHelpers.groupContacts(loadedContacts)
                        val groupIndex = MultiSelectContactPickerHelpers.buildMultiNumberGroupIndex(groupedContacts)
                        val filteredGroups =
                            MultiSelectContactPickerHelpers.filterContactGroups(groupedContacts, activeQuery)
                        ContactPickerLoadResult(
                            contacts = loadedContacts,
                            grouped = groupedContacts,
                            multiNumberIndex = groupIndex,
                            filtered = filteredGroups,
                        )
                    }
                if (latestContactsGeneration != targetGeneration) {
                    if (_uiState.value.showContactPickerSheet && contactsResolver.hasReadContactsPermission()) {
                        loadAllContacts()
                    }
                    return@launch
                }
                cachedContactPickerGroups = loadResult.grouped
                multiNumberGroupIdsByPhoneKey = loadResult.multiNumberIndex
                loadedContactPickerGeneration = targetGeneration
                val preExpanded = computePreExpandedGroupIds(_uiState.value.selectedRecipients)
                _uiState.update {
                    it.copy(
                        isLoadingAllContacts = false,
                        allContacts = loadResult.contacts,
                        filteredContactPickerGroups = loadResult.filtered,
                        preExpandedContactGroupIds = preExpanded,
                        contactPickerExpandedGroupIds = it.contactPickerExpandedGroupIds + preExpanded,
                    )
                }
                val latestQuery = _uiState.value.contactPickerSearchQuery
                if (latestQuery != activeQuery) {
                    onContactPickerSearchQueryChanged(latestQuery)
                }
            }
    }

    private data class ContactPickerLoadResult(
        val contacts: List<ContactSummary>,
        val grouped: List<MultiSelectContactGroup>,
        val multiNumberIndex: Map<String, Set<String>>,
        val filtered: List<MultiSelectContactGroup>,
    )

    fun onOpenRecipientGroupsSheet() {
        val current = _uiState.value
        if (current.isEditingScheduledSms || current.isSendCountdownActive) return
        _uiState.update {
            it.copy(
                showRecipientGroupsSheet = true,
                savedRecipientListSheetFeedback = null,
            )
        }
        loadSavedRecipientLists()
        loadContactLabels()
    }

    fun onDismissRecipientGroupsSheet() {
        _uiState.update {
            it.copy(
                showRecipientGroupsSheet = false,
                savedRecipientListSheetFeedback = null,
            )
        }
    }

    fun onApplyContactLabelGroup(group: ContactLabelGroup) {
        val currentState = _uiState.value
        if (currentState.isEditingScheduledSms || currentState.isSendCountdownActive) return
        if (group.members.isEmpty()) {
            _uiState.update {
                it.copy(
                    showRecipientGroupsSheet = false,
                    savedRecipientListSheetFeedback = null,
                )
            }
            return
        }
        contactSearchJob?.cancel()
        _uiState.update { current ->
            var nextChips = current.selectedRecipients
            for (member in group.members) {
                nextChips =
                    ComposeRecipientChipHelpers.addChipIfAbsent(
                        nextChips,
                        SelectedRecipientChip(
                            phoneNumber = member.phoneNumber,
                            displayName = member.displayName.takeIf { it.isNotBlank() && it != member.phoneNumber },
                            photoThumbnailUri = member.photoThumbnailUri,
                        ),
                    )
            }
            current.copy(
                selectedRecipients = nextChips,
                recipientQuery = "",
                recipients = ComposeRecipientChipHelpers.formatRecipientsString(nextChips, ""),
                contactSuggestions = emptyList(),
                showRecipientGroupsSheet = false,
                savedRecipientListSheetFeedback = null,
                recipientValidationError = null,
                recipientValidationErrorText = null,
                statusMessage = null,
                statusText = null,
                isStatusError = false,
                lastFailedAction = null,
                isDraftSaved = false,
            )
        }
        scheduleDraftPersist()
        recalculateMmsBudget()
    }

    fun onApplySavedRecipientList(savedList: SavedRecipientList) {
        val currentState = _uiState.value
        if (currentState.isEditingScheduledSms || currentState.isSendCountdownActive) return
        if (savedList.members.isEmpty()) {
            _uiState.update {
                it.copy(
                    showRecipientGroupsSheet = false,
                    savedRecipientListSheetFeedback = null,
                )
            }
            return
        }
        contactSearchJob?.cancel()
        hasManualMultiRecipientSendModeOverride = true
        _uiState.update { current ->
            var nextChips = current.selectedRecipients
            for (member in savedList.members) {
                nextChips =
                    ComposeRecipientChipHelpers.addChipIfAbsent(
                        nextChips,
                        SelectedRecipientChip(
                            phoneNumber = member.phoneNumber,
                            displayName = member.displayName,
                        ),
                    )
            }
            val restoredMode =
                if (!current.isCarrierGroupMmsEnabled &&
                    savedList.defaultSendMode == MultiRecipientSendMode.GROUP_MMS
                ) {
                    MultiRecipientSendMode.MASS_SMS
                } else {
                    savedList.defaultSendMode
                }
            current.copy(
                selectedRecipients = nextChips,
                recipientQuery = "",
                recipients = ComposeRecipientChipHelpers.formatRecipientsString(nextChips, ""),
                multiRecipientSendMode = restoredMode,
                contactSuggestions = emptyList(),
                showRecipientGroupsSheet = false,
                savedRecipientListSheetFeedback = null,
                recipientValidationError = null,
                recipientValidationErrorText = null,
                statusMessage = null,
                statusText = null,
                isStatusError = false,
                lastFailedAction = null,
                isDraftSaved = false,
            )
        }
        scheduleDraftPersist()
        recalculateMmsBudget()
    }

    fun onOpenSaveListDialog(targetListId: String? = null) {
        val current = _uiState.value
        if (current.isEditingScheduledSms || current.isSendCountdownActive) return
        if (targetListId == null) {
            val committed = commitPendingRecipientQueryIfPresent()
            if (committed.selectedRecipients.size < 2) return
        }
        val existingName =
            targetListId
                ?.let { id ->
                    _uiState.value.savedRecipientLists
                        .firstOrNull { it.id == id }
                        ?.name
                }.orEmpty()
        _uiState.update {
            it.copy(
                showSaveListDialog = true,
                saveListDialogTargetId = targetListId,
                saveListDialogInitialName = existingName,
                saveListDialogError = null,
                saveListDialogErrorText = null,
            )
        }
    }

    fun onDismissSaveListDialog() {
        _uiState.update {
            it.copy(
                showSaveListDialog = false,
                saveListDialogTargetId = null,
                saveListDialogInitialName = "",
                saveListDialogError = null,
                saveListDialogErrorText = null,
            )
        }
    }

    fun onConfirmSaveRecipientList(rawName: String) {
        val current = _uiState.value
        if (current.isEditingScheduledSms || current.isSendCountdownActive) return
        val targetId = current.saveListDialogTargetId
        if (targetId != null) {
            confirmRenameSavedRecipientList(current, targetId, rawName)
        } else {
            confirmCreateOrOverwriteSavedRecipientList(rawName)
        }
    }

    private fun confirmRenameSavedRecipientList(
        current: ComposeUiState,
        targetId: String,
        rawName: String,
    ) {
        val renamed =
            ComposeSavedListsStorage.renameById(
                existing = current.savedRecipientLists,
                listId = targetId,
                rawNewName = rawName,
                nowEpochMillis = System.currentTimeMillis(),
            )
        if (renamed == null) {
            setSaveListDialogError(ComposeUiText.Resource(R.string.compose_save_list_name_required))
            return
        }
        val cleanedName = ComposeSavedListsStorage.sanitizeListName(rawName)
        persistSavedRecipientLists(
            updatedLists = renamed,
            statusText = ComposeUiText.Resource(R.string.compose_saved_list_updated_status, listOf(cleanedName)),
            closeDialog = true,
        )
    }

    private fun confirmCreateOrOverwriteSavedRecipientList(rawName: String) {
        val committed = commitPendingRecipientQueryIfPresent()
        val members =
            committed.selectedRecipients.map { chip ->
                SavedRecipientListMember(
                    phoneNumber = chip.phoneNumber,
                    displayName = chip.displayName,
                )
            }
        val result =
            ComposeSavedListsStorage.createOrOverwrite(
                existing = committed.savedRecipientLists,
                rawName = rawName,
                defaultSendMode = committed.effectiveMultiRecipientSendMode,
                rawMembers = members,
                nowEpochMillis = System.currentTimeMillis(),
            )
        when (result) {
            SaveRecipientListResult.BlankName ->
                setSaveListDialogError(ComposeUiText.Resource(R.string.compose_save_list_name_required))
            SaveRecipientListResult.TooFewMembers -> onDismissSaveListDialog()
            SaveRecipientListResult.LimitReached ->
                setSaveListDialogError(
                    ComposeUiText.Resource(
                        R.string.compose_save_list_limit_reached,
                        listOf(ComposeSavedListsStorage.MAX_SAVED_LISTS),
                    ),
                )
            is SaveRecipientListResult.Success -> {
                val statusRes =
                    if (result.wasOverwritten) {
                        R.string.compose_saved_list_updated_status
                    } else {
                        R.string.compose_saved_list_saved_status
                    }
                persistSavedRecipientLists(
                    updatedLists = result.updatedLists,
                    statusText = ComposeUiText.Resource(statusRes, listOf(result.savedList.name)),
                    closeDialog = true,
                )
            }
        }
    }

    private fun setSaveListDialogError(errorText: ComposeUiText) {
        _uiState.update {
            it.copy(
                saveListDialogError = null,
                saveListDialogErrorText = errorText,
            )
        }
    }

    private var nextSavedListFeedbackId: Long = 1L
    private var nextSubjectRemovalUndoId: Long = 1L

    fun onOverwriteSavedRecipientList(listId: String) {
        val current = _uiState.value
        if (current.isEditingScheduledSms || current.isSendCountdownActive) return
        val committed = commitPendingRecipientQueryIfPresent()
        val members =
            committed.selectedRecipients.map { chip ->
                SavedRecipientListMember(
                    phoneNumber = chip.phoneNumber,
                    displayName = chip.displayName,
                )
            }
        val targetName = committed.savedRecipientLists.firstOrNull { it.id == listId }?.name ?: return
        val updated =
            ComposeSavedListsStorage.overwriteById(
                existing = committed.savedRecipientLists,
                listId = listId,
                defaultSendMode = committed.effectiveMultiRecipientSendMode,
                rawMembers = members,
                nowEpochMillis = System.currentTimeMillis(),
            ) ?: return
        val feedback =
            SavedRecipientListSheetFeedback.Overwritten(
                id = nextSavedListFeedbackId++,
                listName = targetName,
            )
        persistSavedRecipientLists(
            updatedLists = updated,
            statusText = ComposeUiText.Resource(R.string.compose_saved_list_updated_status, listOf(targetName)),
            closeDialog = false,
            sheetFeedback = feedback,
        )
    }

    fun onDeleteSavedRecipientList(listId: String) {
        val current = _uiState.value
        if (current.isEditingScheduledSms || current.isSendCountdownActive) return
        val originalIndex = current.savedRecipientLists.indexOfFirst { it.id == listId }
        if (originalIndex < 0) return
        val deletedSnapshot = current.savedRecipientLists[originalIndex]
        val updated = ComposeSavedListsStorage.deleteById(current.savedRecipientLists, listId)
        val feedback =
            SavedRecipientListSheetFeedback.Deleted(
                id = nextSavedListFeedbackId++,
                snapshot =
                    SavedRecipientListDeletionSnapshot(
                        list = deletedSnapshot,
                        originalIndex = originalIndex,
                    ),
            )
        persistSavedRecipientLists(
            updatedLists = updated,
            statusText = null,
            closeDialog = false,
            sheetFeedback = feedback,
        )
    }

    fun onUndoDeleteSavedRecipientList(snapshot: SavedRecipientListDeletionSnapshot) {
        val current = _uiState.value
        if (current.isEditingScheduledSms || current.isSendCountdownActive) return
        if (current.savedRecipientLists.any { it.id == snapshot.list.id }) {
            onClearSavedRecipientListSheetFeedback()
            return
        }
        val restoredLists =
            current.savedRecipientLists.toMutableList().apply {
                add(snapshot.originalIndex.coerceIn(0, size), snapshot.list)
            }
        persistSavedRecipientLists(
            updatedLists = restoredLists,
            statusText = null,
            closeDialog = false,
            clearSheetFeedback = true,
        )
    }

    fun onClearSavedRecipientListSheetFeedback(feedbackId: Long? = null) {
        _uiState.update { current ->
            val currentFeedback = current.savedRecipientListSheetFeedback
            if (currentFeedback == null || (feedbackId != null && currentFeedback.id != feedbackId)) {
                current
            } else {
                current.copy(savedRecipientListSheetFeedback = null)
            }
        }
    }

    private fun loadSavedRecipientLists() {
        if (appMetadataDao == null) return
        viewModelScope.launch {
            val loaded = savedListsStorage.loadAll()
            _uiState.update { it.copy(savedRecipientLists = loaded) }
        }
    }

    private fun persistSavedRecipientLists(
        updatedLists: List<SavedRecipientList>,
        statusText: ComposeUiText?,
        closeDialog: Boolean,
        sheetFeedback: SavedRecipientListSheetFeedback? = null,
        clearSheetFeedback: Boolean = false,
    ) {
        _uiState.update { current ->
            val nextFeedback =
                when {
                    sheetFeedback != null -> sheetFeedback
                    clearSheetFeedback -> null
                    else -> current.savedRecipientListSheetFeedback
                }
            current.copy(
                savedRecipientLists = updatedLists,
                savedRecipientListSheetFeedback = nextFeedback,
                showSaveListDialog = if (closeDialog) false else current.showSaveListDialog,
                saveListDialogTargetId = if (closeDialog) null else current.saveListDialogTargetId,
                saveListDialogInitialName = if (closeDialog) "" else current.saveListDialogInitialName,
                saveListDialogError = if (closeDialog) null else current.saveListDialogError,
                saveListDialogErrorText = if (closeDialog) null else current.saveListDialogErrorText,
                statusMessage = if (statusText != null) null else current.statusMessage,
                statusText = statusText ?: current.statusText,
                isStatusError = if (statusText != null) false else current.isStatusError,
            )
        }
        viewModelScope.launch {
            val persisted = savedListsStorage.saveAll(updatedLists)
            _uiState.update { it.copy(savedRecipientLists = persisted) }
        }
    }

    private fun loadContactLabels() {
        contactLabelsJob?.cancel()
        if (!contactsResolver.hasReadContactsPermission()) {
            _uiState.update {
                it.copy(
                    hasReadContactsPermission = false,
                    isLoadingContactLabels = false,
                    contactLabels = emptyList(),
                )
            }
            return
        }
        _uiState.update { it.copy(isLoadingContactLabels = true) }
        contactLabelsJob =
            viewModelScope.launch {
                val labels =
                    withContext(ioDispatcher) {
                        contactsResolver.queryContactLabels()
                    }
                _uiState.update {
                    it.copy(
                        isLoadingContactLabels = false,
                        contactLabels = labels,
                    )
                }
            }
    }

    fun onSelectContactSuggestion(contact: ContactSummary) {
        if (_uiState.value.isSendCountdownActive) return
        contactSearchJob?.cancel()
        _uiState.update { current ->
            val nextChips =
                ComposeRecipientChipHelpers.addChipIfAbsent(
                    current.selectedRecipients,
                    SelectedRecipientChip(
                        phoneNumber = contact.phoneNumber,
                        displayName = contact.displayName.takeIf { it.isNotBlank() && it != contact.phoneNumber },
                        photoThumbnailUri = contact.photoThumbnailUri,
                    ),
                )
            current.copy(
                selectedRecipients = nextChips,
                recipientQuery = "",
                recipients = ComposeRecipientChipHelpers.formatRecipientsString(nextChips, ""),
                contactSuggestions = emptyList(),
                multiNumberContactChoices = emptyList(),
                recipientValidationError = null,
                recipientValidationErrorText = null,
                statusMessage = null,
                statusText = null,
                isDraftSaved = false,
            )
        }
        scheduleDraftPersist()
    }

    fun onPickedContactUri(contactUri: Uri?) {
        if (contactUri == null || _uiState.value.isSendCountdownActive) return
        viewModelScope.launch {
            val matches =
                withContext(ioDispatcher) {
                    contactsResolver.resolveContactFromPickedUri(contactUri)
                }
            when {
                matches.isEmpty() -> {
                    _uiState.update {
                        it.copy(
                            statusMessage = null,
                            statusText = ComposeUiText.Resource(R.string.compose_contact_no_phone_number),
                        )
                    }
                }
                matches.size == 1 -> {
                    val chosen = matches.first()
                    _uiState.update { current ->
                        val nextChips =
                            ComposeRecipientChipHelpers.addChipIfAbsent(
                                current.selectedRecipients,
                                SelectedRecipientChip(
                                    phoneNumber = chosen.phoneNumber,
                                    displayName = chosen.displayName.takeIf { it.isNotBlank() && it != chosen.phoneNumber },
                                    photoThumbnailUri = chosen.photoThumbnailUri,
                                ),
                            )
                        current.copy(
                            selectedRecipients = nextChips,
                            recipientQuery = "",
                            recipients = ComposeRecipientChipHelpers.formatRecipientsString(nextChips, ""),
                            contactSuggestions = emptyList(),
                            multiNumberContactChoices = emptyList(),
                            statusMessage = null,
                            statusText = null,
                            isDraftSaved = false,
                        )
                    }
                    scheduleDraftPersist()
                }
                else -> {
                    _uiState.update {
                        it.copy(
                            multiNumberContactChoices = matches,
                            multiNumberContactPurpose = MultiNumberContactPurpose.ADD_RECIPIENT,
                            contactSuggestions = emptyList(),
                            statusMessage = null,
                            statusText = null,
                        )
                    }
                }
            }
        }
    }

    fun onPickedContactForTextInsert(contactUri: Uri?) {
        if (contactUri == null || _uiState.value.isSendCountdownActive) return
        viewModelScope.launch {
            val matches =
                withContext(ioDispatcher) {
                    contactsResolver.resolveContactFromPickedUri(contactUri)
                }
            when {
                matches.isEmpty() -> {
                    _uiState.update {
                        it.copy(
                            statusMessage = null,
                            statusText = ComposeUiText.Resource(R.string.compose_contact_no_phone_number),
                            isStatusError = true,
                        )
                    }
                }
                matches.size == 1 -> insertContactSummaryAsPlainText(matches.first())
                else -> {
                    _uiState.update {
                        it.copy(
                            multiNumberContactChoices = matches,
                            multiNumberContactPurpose = MultiNumberContactPurpose.INSERT_TEXT,
                            contactSuggestions = emptyList(),
                            statusMessage = null,
                            statusText = null,
                            isStatusError = false,
                        )
                    }
                }
            }
        }
    }

    private fun insertContactSummaryAsPlainText(contact: ContactSummary) {
        val formatted = contact.formatAsPlainText()
        if (formatted.isEmpty()) {
            _uiState.update {
                it.copy(
                    multiNumberContactChoices = emptyList(),
                    multiNumberContactPurpose = MultiNumberContactPurpose.ADD_RECIPIENT,
                    statusMessage = null,
                    statusText = ComposeUiText.Resource(R.string.compose_contact_no_phone_number),
                    isStatusError = true,
                )
            }
            return
        }
        val nextBody = QuickReplyDefaults.insertTemplate(_uiState.value.body, formatted)
        _uiState.update {
            it.copy(
                multiNumberContactChoices = emptyList(),
                multiNumberContactPurpose = MultiNumberContactPurpose.ADD_RECIPIENT,
                statusMessage = null,
                statusText = null,
                isStatusError = false,
            )
        }
        onBodyChanged(nextBody)
    }

    fun onSelectMultiNumberContact(contact: ContactSummary) {
        if (_uiState.value.isSendCountdownActive) return
        if (_uiState.value.multiNumberContactPurpose == MultiNumberContactPurpose.INSERT_TEXT) {
            insertContactSummaryAsPlainText(contact)
            return
        }
        _uiState.update { current ->
            val nextChips =
                ComposeRecipientChipHelpers.addChipIfAbsent(
                    current.selectedRecipients,
                    SelectedRecipientChip(
                        phoneNumber = contact.phoneNumber,
                        displayName = contact.displayName.takeIf { it.isNotBlank() && it != contact.phoneNumber },
                        photoThumbnailUri = contact.photoThumbnailUri,
                    ),
                )
            current.copy(
                selectedRecipients = nextChips,
                recipientQuery = "",
                recipients = ComposeRecipientChipHelpers.formatRecipientsString(nextChips, ""),
                multiNumberContactChoices = emptyList(),
                multiNumberContactPurpose = MultiNumberContactPurpose.ADD_RECIPIENT,
                contactSuggestions = emptyList(),
                statusMessage = null,
                statusText = null,
                isDraftSaved = false,
            )
        }
        scheduleDraftPersist()
    }

    fun dismissMultiNumberContactDialog() {
        _uiState.update {
            it.copy(
                multiNumberContactChoices = emptyList(),
                multiNumberContactPurpose = MultiNumberContactPurpose.ADD_RECIPIENT,
            )
        }
    }

    private fun refreshContactSuggestions(queryText: String) {
        contactSearchJob?.cancel()
        val activeToken = ComposeRecipientHelpers.activeRecipientToken(queryText)
        if (activeToken.isEmpty() || !contactsResolver.hasReadContactsPermission()) {
            _uiState.update { it.copy(contactSuggestions = emptyList()) }
            return
        }
        contactSearchJob =
            viewModelScope.launch {
                if (contactSearchDebounceMs > 0L) {
                    delay(contactSearchDebounceMs)
                }
                val suggestions =
                    withContext(ioDispatcher) {
                        contactsResolver.searchContactsCancellable(
                            activeToken,
                            limit = ContactsResolver.DEFAULT_SEARCH_LIMIT,
                        )
                    }
                _uiState.update { current ->
                    if (ComposeRecipientHelpers.activeRecipientToken(current.effectiveRecipientQuery) == activeToken) {
                        current.copy(contactSuggestions = suggestions)
                    } else {
                        current
                    }
                }
            }
    }

    fun onBodyChanged(next: String) {
        if (_uiState.value.isSendCountdownActive) return
        _uiState.update { current ->
            current.copy(
                body = next,
                forceSmsForLongDraft = if (next.isBlank()) false else current.forceSmsForLongDraft,
                mmsBudget = current.mmsBudget?.withTextBody(next),
                statusMessage = null,
                statusText = null,
                isStatusError = false,
                lastFailedAction = null,
                isDraftSaved = false,
            )
        }
        scheduleDraftPersist()
    }

    fun persistDraftImmediately() {
        draftPersistJob?.cancel()
        if (suppressDraftPersistOnExit) return
        val snapshot = _uiState.value
        if (snapshot.sentSuccessfully || snapshot.scheduledSuccessfully || snapshot.isEditingScheduledSms) {
            return
        }
        draftPersistJob =
            viewModelScope.launch {
                persistDraftSnapshot(snapshot)
            }
    }

    /**
     * Transfers unsent compose text, MMS subject, and staged attachments into [target] before
     * navigating to the existing conversation and popping Compose. Clears compose-only draft keys
     * without deleting transferred staged attachment files and suppresses exit re-persistence.
     *
     * Returns `false` if [target] is invalid, vaulted (fail-closed), or Compose is currently
     * sending/editing a scheduled message or already handing off.
     */
    @Suppress("ReturnCount")
    suspend fun handoffDraftToExistingConversation(target: ComposeExistingConversationTarget): Boolean {
        val trimmedAddress = target.senderAddress.trim()
        if (target.threadId <= 0L || trimmedAddress.isEmpty()) return false
        val currentState = _uiState.value
        if (currentState.isEditingScheduledSms || currentState.isSendCountdownActive || currentState.isSending) {
            return false
        }
        if (isHandingOffExistingConversation) return false
        isHandingOffExistingConversation = true
        try {
            val vaultSnapshot = existingConversationResolver.loadVaultSnapshotOrNull()
            if (vaultSnapshot == null || vaultSnapshot.isVaulted(threadId = target.threadId, address = trimmedAddress)) {
                return false
            }
            attachmentStagingJob?.join()
            draftPersistJob?.cancel()
            suppressDraftPersistOnExit = true
            val snapshot = _uiState.value
            draftHandoffCoordinator.handoffToExistingThread(
                target = target.copy(senderAddress = trimmedAddress),
                body = snapshot.body,
                subject = snapshot.subject,
                attachments = snapshot.pendingAttachments,
                roleHeld = smsRoleController.isSmsRoleHeld(),
            )
            _uiState.update { current ->
                current.copy(
                    body = "",
                    subject = "",
                    isSubjectFieldVisible = false,
                    pendingAttachments = emptyList(),
                    mmsBudget = null,
                    isDraftSaved = false,
                )
            }
            return true
        } finally {
            isHandingOffExistingConversation = false
        }
    }

    private fun scheduleDraftPersist() {
        if (suppressDraftPersistOnExit || _uiState.value.isEditingScheduledSms) return
        draftPersistJob?.cancel()
        draftPersistJob =
            viewModelScope.launch {
                delay(COMPOSE_DRAFT_DEBOUNCE_MS)
                persistDraftSnapshot(_uiState.value)
            }
    }

    private suspend fun persistDraftSnapshot(snapshot: ComposeUiState) {
        if (suppressDraftPersistOnExit) return
        if (snapshot.sentSuccessfully || snapshot.scheduledSuccessfully || snapshot.isEditingScheduledSms) {
            return
        }
        val hasContent =
            draftStorage.persist(
                recipients = snapshot.recipients,
                parsedRecipients = snapshot.parsedRecipients,
                body = snapshot.body,
                roleHeld = smsRoleController.isSmsRoleHeld(),
                attachments = snapshot.pendingAttachments,
                subject = snapshot.subject,
            )
        _uiState.update { current ->
            val textMatches =
                current.recipients == snapshot.recipients &&
                    current.body == snapshot.body &&
                    current.subject == snapshot.subject
            if (textMatches && current.pendingAttachments == snapshot.pendingAttachments) {
                current.copy(isDraftSaved = hasContent)
            } else {
                current
            }
        }
    }

    private suspend fun clearPersistedDraft(recipientSnapshot: List<String>) {
        draftPersistJob?.cancel()
        draftStorage.clear(
            recipientSnapshot = recipientSnapshot,
            roleHeld = smsRoleController.isSmsRoleHeld(),
            inMemoryAttachments = _uiState.value.pendingAttachments,
        )
    }

    fun onAddAttachment(uri: Uri) {
        if (_uiState.value.isEditingScheduledSms || _uiState.value.isSendCountdownActive) return
        stageSharedAttachmentUris(listOf(uri))
    }

    fun stageSharedAttachmentUriStrings(uriStrings: List<String>) {
        if (uriStrings.isEmpty() || _uiState.value.isEditingScheduledSms || _uiState.value.isSendCountdownActive) return
        val parsed = ArrayList<Uri>(uriStrings.size)
        var invalidCount = 0
        for (raw in uriStrings) {
            val cleaned = raw.trim()
            val uri = if (cleaned.isNotEmpty()) runCatching { cleaned.toUri() }.getOrNull() else null
            if (uri == null || !ComposeAttachmentValidator.isAllowedAttachmentUri(cleaned)) {
                invalidCount++
            } else {
                parsed += uri
            }
        }
        if (invalidCount > 0 && parsed.isEmpty()) {
            _uiState.update {
                it.copy(
                    attachmentValidationError = null,
                    attachmentValidationErrorText =
                        ComposeUiText.Resource(R.string.compose_attachment_invalid_source_error),
                )
            }
            return
        }
        stageSharedAttachmentUris(
            uris = parsed,
            preExistingError =
                if (invalidCount > 0) {
                    ComposeUiText.PluralResource(
                        resId = R.plurals.compose_attachment_skipped_invalid_error,
                        quantity = invalidCount,
                        args = listOf(invalidCount),
                    )
                } else {
                    null
                },
        )
    }

    fun stageSharedAttachmentUris(
        uris: List<Uri>,
        preExistingError: ComposeUiText? = null,
    ) {
        if (uris.isEmpty() || _uiState.value.isEditingScheduledSms || _uiState.value.isSendCountdownActive) return
        val subId = _uiState.value.selectedSubscriptionId
        attachmentStagingJob =
            viewModelScope.launch {
                val inspected =
                    withContext(ioDispatcher) {
                        inspectAndValidateSharedAttachments(uris, subId, preExistingError)
                    }
                var shouldRecalculate = false
                var retainedUris = emptySet<String>()
                _uiState.update { current ->
                    val transition =
                        applyValidatedSharedAttachments(current, inspected.validAttachments, inspected.errors)
                    shouldRecalculate = transition.shouldRecalculate
                    retainedUris = transition.nextState.pendingAttachments.mapTo(HashSet()) { it.uri }
                    transition.nextState
                }
                val orphanedStaged = inspected.newlyStagedAttachments.filter { it.uri !in retainedUris }
                if (orphanedStaged.isNotEmpty()) {
                    withContext(ioDispatcher) {
                        draftMmsAttachmentStore?.deleteStagedAttachments(orphanedStaged)
                    }
                }
                if (shouldRecalculate) {
                    recalculateMmsBudget()
                }
                if (inspected.validAttachments.isNotEmpty()) {
                    scheduleDraftPersist()
                }
            }
    }

    private data class InspectedSharedAttachments(
        val validAttachments: List<DraftMmsAttachment>,
        val newlyStagedAttachments: List<DraftMmsAttachment>,
        val errors: List<ComposeUiText>,
    )

    private fun inspectAndValidateSharedAttachments(
        uris: List<Uri>,
        subId: Int,
        preExistingError: ComposeUiText?,
    ): InspectedSharedAttachments {
        val effectiveSubId = if (subId >= 0) subId else SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
        val maxBytes =
            runCatching {
                mmsCarrierConfigResolver?.resolveForSubscription(effectiveSubId)?.maxMessageSizeBytes
            }.getOrNull() ?: MmsCarrierConfig.DEFAULT_MAX_MESSAGE_SIZE_BYTES
        val accepted = ArrayList<DraftMmsAttachment>(uris.size)
        val newlyStaged = ArrayList<DraftMmsAttachment>()
        val rejectedErrors = ArrayList<ComposeUiText>()
        if (preExistingError != null) {
            rejectedErrors += preExistingError
        }
        for (uri in uris) {
            val attachment = inspectDraftAttachmentWithFallback(uri, mmsAttachmentUriLoader)
            when (val validation = ComposeAttachmentValidator.validate(attachment, maxBytes)) {
                AttachmentValidationResult.Valid -> {
                    val wasAlreadyStaged = MmsDraftAttachmentCodec.isStagedDraftTokenUri(attachment.uri)
                    val staged = stageValidatedAttachment(uri, attachment)
                    accepted += staged
                    if (!wasAlreadyStaged && MmsDraftAttachmentCodec.isStagedDraftTokenUri(staged.uri)) {
                        newlyStaged += staged
                    }
                }
                is AttachmentValidationResult.Invalid -> rejectedErrors += validation.errorText
            }
        }
        return InspectedSharedAttachments(
            validAttachments = accepted,
            newlyStagedAttachments = newlyStaged,
            errors = rejectedErrors,
        )
    }

    private fun stageValidatedAttachment(
        uri: Uri,
        inspected: DraftMmsAttachment,
    ): DraftMmsAttachment {
        val store = draftMmsAttachmentStore
        val loader = mmsAttachmentUriLoader
        if (store != null && loader != null && !MmsDraftAttachmentCodec.isStagedDraftTokenUri(inspected.uri)) {
            return store.stageFromLoader(uri, loader) ?: inspected
        }
        return inspected
    }

    fun openStagedAttachmentInputStream(rawUri: String): InputStream? = draftMmsAttachmentStore?.openInputStream(rawUri)

    private data class ValidatedSharedAttachmentTransition(
        val nextState: ComposeUiState,
        val shouldRecalculate: Boolean,
    )

    private fun applyValidatedSharedAttachments(
        current: ComposeUiState,
        validAttachments: List<DraftMmsAttachment>,
        errors: List<ComposeUiText>,
    ): ValidatedSharedAttachmentTransition {
        if (current.isEditingScheduledSms || current.isSendCountdownActive) {
            return ValidatedSharedAttachmentTransition(nextState = current, shouldRecalculate = false)
        }
        var nextAttachments = current.pendingAttachments
        var changed = false
        var shouldRecalculate = false
        for (attachment in validAttachments) {
            val transition = appendDraftAttachmentIfAbsent(nextAttachments, attachment)
            if (transition.changed) {
                nextAttachments = transition.attachments
                changed = true
                shouldRecalculate = shouldRecalculate || transition.shouldRecalculateBudget
            }
        }
        val combinedError =
            when {
                errors.size == 1 -> errors.first()
                errors.size > 1 -> ComposeUiText.Combined(errors.distinct())
                changed -> null
                else -> current.attachmentValidationErrorText
            }
        val updated =
            current.copy(
                pendingAttachments = nextAttachments,
                attachmentValidationError = if (errors.isNotEmpty() || changed) null else current.attachmentValidationError,
                attachmentValidationErrorText = combinedError,
                statusMessage = if (changed) null else current.statusMessage,
                statusText = if (changed) null else current.statusText,
            )
        return ValidatedSharedAttachmentTransition(
            nextState = updated,
            shouldRecalculate = shouldRecalculate,
        )
    }

    fun onRemoveAttachment(uriString: String) {
        if (_uiState.value.isEditingScheduledSms || _uiState.value.isSendCountdownActive) return
        var shouldRecalculate = false
        var changed = false
        _uiState.update { current ->
            val transition = removeDraftAttachmentByUri(current.pendingAttachments, uriString)
            shouldRecalculate = transition.shouldRecalculateBudget
            changed = transition.changed
            current.copy(
                pendingAttachments = transition.attachments,
                mmsBudget = if (transition.attachments.isEmpty()) null else current.mmsBudget,
                statusMessage = null,
                statusText = null,
            )
        }
        if (changed && draftMmsAttachmentStore != null && MmsDraftAttachmentCodec.isStagedDraftTokenUri(uriString)) {
            viewModelScope.launch(ioDispatcher) {
                draftMmsAttachmentStore.deleteStagedAttachment(uriString)
            }
        }
        if (shouldRecalculate) {
            recalculateMmsBudget()
        }
        scheduleDraftPersist()
    }

    suspend fun editStagedPhotoAttachment(
        oldUri: String,
        transform: StagedPhotoTransform,
    ): Boolean {
        val currentSnapshot = _uiState.value
        if (currentSnapshot.isEditingScheduledSms || currentSnapshot.isSendCountdownActive) return false
        val store = draftMmsAttachmentStore ?: return false
        val staged =
            transformAndRestageStagedPhoto(
                sourceUri = oldUri,
                transform = transform,
                draftMmsAttachmentStore = store,
                attachmentUriLoader = mmsAttachmentUriLoader,
            ) ?: return false

        var changed = false
        var updatedAttachments: List<DraftMmsAttachment> = emptyList()
        _uiState.update { current ->
            if (current.isEditingScheduledSms || current.isSendCountdownActive) {
                return@update current
            }
            val transition = replaceDraftAttachmentByUri(current.pendingAttachments, oldUri, staged)
            changed = transition.changed
            updatedAttachments = transition.attachments
            if (!transition.changed) {
                current
            } else {
                current.copy(
                    pendingAttachments = transition.attachments,
                    statusMessage = null,
                    statusText = null,
                )
            }
        }
        if (!changed) {
            withContext(ioDispatcher) {
                store.deleteStagedAttachment(staged.uri)
            }
            return false
        }
        if (shouldDeleteSupersededStagedAttachment(oldUri, updatedAttachments)) {
            viewModelScope.launch(ioDispatcher) {
                store.deleteStagedAttachment(oldUri)
            }
        }
        recalculateMmsBudget()
        scheduleDraftPersist()
        return true
    }

    private fun recalculateMmsBudget() {
        recalculateDraftMmsBudget(
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
            uiState = _uiState,
            readPendingAttachments = { it.pendingAttachments },
            readTextBody = { it.effectiveBodyWithSignature },
            readSubscriptionId = { it.selectedSubscriptionId },
            withMmsBudget = { state, budget -> state.copy(mmsBudget = budget) },
            carrierConfigResolver = mmsCarrierConfigResolver,
            attachmentUriLoader = mmsAttachmentUriLoader,
            attachmentPreparer = mmsAttachmentPreparer,
        )
    }

    fun onOpenScheduleSheet() {
        val snapshot = commitPendingRecipientQueryIfPresent()
        if (!snapshot.canSchedule) return
        if (!snapshot.isEditingScheduledSms) {
            val validation = ComposeRecipientValidator.validate(snapshot.parsedRecipients)
            if (validation is RecipientValidationResult.Invalid) {
                _uiState.update {
                    it.copy(
                        recipientValidationError = null,
                        recipientValidationErrorText = validation.errorText,
                        statusMessage = null,
                        statusText = null,
                    )
                }
                return
            }
        }
        val canExact = effectiveCapabilityCoordinator.snapshot.value.canScheduleExactAlarms
        val defaultCustom =
            snapshot.customScheduledEpochMillis
                ?: ScheduleSendPresetResolver
                    .resolvePreset(ScheduleSendPreset.CUSTOM)
                    .epochMillis
        _uiState.update {
            it.copy(
                showScheduleSheet = true,
                canScheduleExactAlarms = canExact,
                customScheduledEpochMillis = defaultCustom,
                scheduleValidationError = null,
                scheduleValidationErrorText = null,
                statusMessage = null,
                statusText = null,
            )
        }
        refreshExactAlarmCapabilityIntoState(
            scope = viewModelScope,
            capabilityCoordinator = effectiveCapabilityCoordinator,
            uiState = _uiState,
            readCanScheduleExactAlarms = { it.canScheduleExactAlarms },
            withCanScheduleExactAlarms = { state, canScheduleExactAlarms ->
                state.copy(canScheduleExactAlarms = canScheduleExactAlarms)
            },
        )
    }

    fun onDismissScheduleSheet() {
        _uiState.update {
            it.copy(
                showScheduleSheet = false,
                scheduleValidationError = null,
                scheduleValidationErrorText = null,
            )
        }
    }

    fun onSelectSchedulePreset(preset: SchedulePresetOption) {
        val now = System.currentTimeMillis()
        _uiState.update { current ->
            val validated =
                SharedSchedulePresetValidator.selectPreset(
                    preset = preset.toSharedPreset(),
                    currentCustomEpochMillis = current.customScheduledEpochMillis,
                    nowEpochMillis = now,
                )
            current.copy(
                selectedPreset = validated.selectedPreset.toComposePreset(),
                customScheduledEpochMillis = validated.customScheduledEpochMillis,
                scheduleValidationError = null,
                scheduleValidationErrorText =
                    validated.validationErrorRes?.let { ComposeUiText.Resource(it) },
            )
        }
    }

    fun onAdjustCustomSchedule(
        deltaDays: Long = 0L,
        deltaMinutes: Long = 0L,
    ) {
        val now = System.currentTimeMillis()
        _uiState.update { current ->
            ComposeViewModelHelpers.adjustCustomSchedule(current, now, deltaDays, deltaMinutes)
        }
    }

    fun onSetCustomScheduleEpochMillis(
        epochMillis: Long,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        _uiState.update { current ->
            val validated =
                SharedSchedulePresetValidator.setCustomSchedule(
                    epochMillis = epochMillis,
                    nowEpochMillis = nowEpochMillis,
                )
            current.copy(
                selectedPreset = validated.selectedPreset.toComposePreset(),
                customScheduledEpochMillis = validated.customScheduledEpochMillis,
                scheduleValidationError = null,
                scheduleValidationErrorText =
                    validated.validationErrorRes?.let { ComposeUiText.Resource(it) },
            )
        }
    }

    fun onSelectScheduleRecurrenceRule(recurrenceRule: String?) {
        val normalized = ReminderRecurrenceCalculator.normalizeSupportedRule(recurrenceRule)
        _uiState.update { current ->
            current.copy(
                selectedRecurrenceRule = normalized,
                selectedRecurrenceEndEpochMillis =
                    if (normalized == null) null else current.selectedRecurrenceEndEpochMillis,
                selectedRecurrenceMaxOccurrences =
                    if (normalized == null) null else current.selectedRecurrenceMaxOccurrences,
            )
        }
    }

    fun onSelectScheduleRecurrenceEndEpochMillis(endEpochMillis: Long?) {
        _uiState.update { current ->
            current.copy(
                selectedRecurrenceEndEpochMillis = endEpochMillis,
                selectedRecurrenceMaxOccurrences =
                    if (endEpochMillis != null) null else current.selectedRecurrenceMaxOccurrences,
            )
        }
    }

    fun onSelectScheduleRecurrenceMaxOccurrences(maxOccurrences: Int?) {
        val normalized = maxOccurrences?.takeIf { it > 0 }
        _uiState.update { current ->
            current.copy(
                selectedRecurrenceMaxOccurrences = normalized,
                selectedRecurrenceEndEpochMillis =
                    if (normalized != null) null else current.selectedRecurrenceEndEpochMillis,
            )
        }
    }

    fun onToggleScheduleAskBeforeSending(enabled: Boolean) {
        _uiState.update { current ->
            current.copy(scheduleAskBeforeSending = enabled)
        }
    }

    fun onConfirmScheduleClicked(nowEpochMillis: Long = System.currentTimeMillis()) {
        val snapshot = commitPendingRecipientQueryIfPresent()
        validateAndDispatchSchedule(
            snapshot = snapshot,
            nowEpochMillis = nowEpochMillis,
            scheduledEpochMillis = null,
            validateRecipients = !snapshot.isEditingScheduledSms,
            promptForSimIfNeeded = true,
            reopenScheduleSheetOnPastTime = false,
        )
    }

    @Suppress("LongParameterList")
    private fun validateAndDispatchSchedule(
        snapshot: ComposeUiState,
        nowEpochMillis: Long,
        scheduledEpochMillis: Long?,
        validateRecipients: Boolean,
        promptForSimIfNeeded: Boolean,
        reopenScheduleSheetOnPastTime: Boolean,
    ) {
        if (!smsRoleController.isSmsRoleHeld()) {
            reportScheduleStatusError(R.string.compose_role_required_schedule_error, clearSmsRoleHeld = true)
            return
        }
        val recipientList = snapshot.parsedRecipients
        if (snapshot.isScheduleInputBlocked(recipientList) || (validateRecipients && hasInvalidScheduleRecipients(recipientList))) {
            return
        }
        val dispatcher = scheduledSmsRadioDispatcher
        val updaterOverride = scheduledMessageUpdaterOverride
        val creatorOverride = scheduledMessageCreatorOverride
        if (!canDispatchSchedule(snapshot, dispatcher, updaterOverride, creatorOverride)) {
            reportScheduleStatusError(R.string.compose_scheduler_unavailable_error)
            return
        }
        val targetScheduledEpochMillis =
            scheduledEpochMillis
                ?: ScheduleSendPresetResolver
                    .resolvePreset(
                        preset = snapshot.selectedPreset.toSharedPreset(),
                        nowEpochMillis = nowEpochMillis,
                        customEpochMillis = snapshot.customScheduledEpochMillis,
                    ).epochMillis
        if (!ScheduleSendTimeCalculator.isFutureTimestamp(targetScheduledEpochMillis, nowEpochMillis)) {
            _uiState.update {
                it.copy(
                    showScheduleSheet = reopenScheduleSheetOnPastTime || it.showScheduleSheet,
                    scheduleValidationError = null,
                    scheduleValidationErrorText =
                        ComposeUiText.Resource(R.string.compose_schedule_future_time_error),
                )
            }
            return
        }
        if (promptForSimIfNeeded && snapshot.shouldPromptForSimBeforeSend) {
            _uiState.update {
                it.copy(
                    showScheduleSheet = false,
                    showSendSimPickerSheet = true,
                    pendingSimPickerAction = ComposePendingSimPickerAction.Schedule(targetScheduledEpochMillis),
                    scheduleValidationError = null,
                    scheduleValidationErrorText = null,
                )
            }
            return
        }
        dispatchValidatedSchedule(
            snapshot = snapshot,
            dispatcher = dispatcher,
            updaterOverride = updaterOverride,
            creatorOverride = creatorOverride,
            recipientList = recipientList,
            scheduledEpochMillis = targetScheduledEpochMillis,
            nowEpochMillis = nowEpochMillis,
        )
    }

    private fun ComposeUiState.isScheduleInputBlocked(recipientList: List<String>): Boolean {
        val isSendActive = isSending || isSendCountdownActive
        val hasContent = body.isNotBlank() || hasAnyAttachments || hasSubject
        return recipientList.isEmpty() || !hasContent || isSendActive
    }

    private fun hasInvalidScheduleRecipients(recipientList: List<String>): Boolean {
        val validation = ComposeRecipientValidator.validate(recipientList)
        if (validation !is RecipientValidationResult.Invalid) return false
        _uiState.update {
            it.copy(
                showScheduleSheet = false,
                recipientValidationError = null,
                recipientValidationErrorText = validation.errorText,
            )
        }
        return true
    }

    private fun reportScheduleStatusError(
        messageResId: Int,
        clearSmsRoleHeld: Boolean = false,
    ) {
        _uiState.update {
            it.copy(
                isSmsRoleHeld = if (clearSmsRoleHeld) false else it.isSmsRoleHeld,
                showScheduleSheet = false,
                statusMessage = null,
                statusText = ComposeUiText.Resource(messageResId),
                isStatusError = true,
                lastFailedAction = null,
            )
        }
    }

    @Suppress("LongParameterList")
    private fun dispatchValidatedSchedule(
        snapshot: ComposeUiState,
        dispatcher: ScheduledSmsRadioDispatcher?,
        updaterOverride: (suspend (ScheduledMessageUpdateArgs) -> com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts?)?,
        creatorOverride: (suspend (ScheduledMessageCreateArgs) -> Boolean)?,
        recipientList: List<String>,
        scheduledEpochMillis: Long,
        nowEpochMillis: Long,
    ) {
        val effectiveSubId =
            snapshot.selectedSubscriptionId
                .takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
        val simLabel = snapshot.selectedSim?.chipLabel

        _uiState.update {
            it.copy(
                isSending = true,
                showScheduleSheet = false,
                scheduleValidationError = null,
                scheduleValidationErrorText = null,
                statusMessage = null,
                statusText = null,
                isStatusError = false,
                lastFailedAction = null,
            )
        }
        launchConfirmSchedule(
            dispatcher = dispatcher,
            updaterOverride = updaterOverride,
            creatorOverride = creatorOverride,
            recipientList = recipientList,
            snapshot = snapshot,
            effectiveSubId = effectiveSubId,
            simLabel = simLabel,
            scheduledEpochMillis = scheduledEpochMillis,
            nowEpochMillis = nowEpochMillis,
        )
    }

    private fun canDispatchSchedule(
        snapshot: ComposeUiState,
        dispatcher: ScheduledSmsRadioDispatcher?,
        updaterOverride: (suspend (ScheduledMessageUpdateArgs) -> com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts?)?,
        creatorOverride: (suspend (ScheduledMessageCreateArgs) -> Boolean)?,
    ): Boolean =
        dispatcher != null ||
            (snapshot.isEditingScheduledSms && updaterOverride != null) ||
            (!snapshot.isEditingScheduledSms && creatorOverride != null)

    @Suppress("LongParameterList")
    private fun launchConfirmSchedule(
        dispatcher: ScheduledSmsRadioDispatcher?,
        updaterOverride: (suspend (ScheduledMessageUpdateArgs) -> com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts?)?,
        creatorOverride: (suspend (ScheduledMessageCreateArgs) -> Boolean)?,
        recipientList: List<String>,
        snapshot: ComposeUiState,
        effectiveSubId: Int?,
        simLabel: String?,
        scheduledEpochMillis: Long,
        nowEpochMillis: Long,
    ) {
        viewModelScope.launch {
            val dao = appMetadataDao
            val resolveSmsBodyForRecipient: (suspend (String) -> String)? =
                if (recipientList.size > 1 && dao != null) {
                    val targetSubId = effectiveSubId ?: snapshot.selectedSubscriptionId
                    { recipient ->
                        val override =
                            resolveConversationSignatureOverrideForRecipient(
                                recipient = recipient,
                                dao = dao,
                            )
                        snapshot.smsBodyForSignatureOverride(
                            conversationOverride = override,
                            subscriptionId = targetSubId,
                        )
                    }
                } else {
                    null
                }
            val outcome =
                runCatching {
                    withContext(ioDispatcher) {
                        ComposeViewModelHelpers.scheduleRecipientsInLedger(
                            dispatcher = dispatcher,
                            recipientList = recipientList,
                            snapshot = snapshot,
                            effectiveSubId = effectiveSubId,
                            simLabel = simLabel,
                            scheduledEpochMillis = scheduledEpochMillis,
                            nowEpochMillis = nowEpochMillis,
                            contactsResolver = contactsResolver,
                            attachmentUriLoader = mmsAttachmentUriLoader,
                            updateScheduledMessageAction = updaterOverride,
                            createScheduledMessageAction = creatorOverride,
                            resolveSmsBodyForRecipient = resolveSmsBodyForRecipient,
                        )
                    }
                }.onFailure { if (it is CancellationException) throw it }
            val succeeded = outcome.getOrDefault(false)
            if (succeeded) {
                clearPersistedDraft(recipientList)
            }
            val stagingError =
                (outcome.exceptionOrNull() as? ScheduledMmsAttachmentStagingException)?.userMessage
            _uiState.update {
                ComposeViewModelHelpers.applyScheduleOutcome(
                    current = it,
                    succeeded = succeeded,
                    scheduledEpochMillis = scheduledEpochMillis,
                    isEditing = snapshot.isEditingScheduledSms,
                    errorMessage = stagingError,
                )
            }
        }
    }

    fun onSendClicked() {
        val snapshot = commitPendingRecipientQueryIfPresent()
        val roleHeld = smsRoleController.isSmsRoleHeld()
        if (!roleHeld) {
            _uiState.update {
                it.copy(
                    isSmsRoleHeld = false,
                    statusMessage = null,
                    statusText = ComposeUiText.Resource(R.string.compose_role_required_send_error),
                    isStatusError = true,
                    lastFailedAction = null,
                )
            }
            return
        }
        val recipientList = snapshot.parsedRecipients
        if (isSendDispatchBlocked(snapshot, recipientList)) {
            return
        }
        val recipientValidation = ComposeRecipientValidator.validate(recipientList)
        if (recipientValidation is RecipientValidationResult.Invalid) {
            _uiState.update {
                it.copy(
                    recipientValidationError = null,
                    recipientValidationErrorText = recipientValidation.errorText,
                    statusMessage = null,
                    statusText = null,
                )
            }
            return
        }

        if (snapshot.shouldPromptForSimBeforeSend) {
            _uiState.update {
                it.copy(
                    showSendSimPickerSheet = true,
                    pendingSimPickerAction = ComposePendingSimPickerAction.SendNow,
                )
            }
            return
        }

        if (snapshot.isMmsMode) {
            dispatchMmsOrFallbackSms(snapshot, recipientList)
            return
        }
        sendSms(snapshot, recipientList)
    }

    private fun isSendDispatchBlocked(
        snapshot: ComposeUiState,
        recipientList: List<String>,
    ): Boolean {
        val hasPayload =
            snapshot.body.isNotBlank() ||
                snapshot.pendingAttachments.isNotEmpty() ||
                snapshot.hasSubject
        val isBusy =
            snapshot.isSending ||
                snapshot.isSendCountdownActive ||
                sendDelayCoordinator.hasPending
        return recipientList.isEmpty() || !hasPayload || isBusy
    }

    private fun dispatchMmsOrFallbackSms(
        snapshot: ComposeUiState,
        recipientList: List<String>,
    ) {
        if (mmsTransportCoordinator != null) {
            sendMms(snapshot, recipientList)
        } else if (snapshot.hasSubject || snapshot.pendingAttachments.isNotEmpty() || snapshot.isLongSmsAutoMms) {
            _uiState.update {
                it.copy(
                    isSending = false,
                    sentSuccessfully = false,
                    statusMessage = null,
                    statusText = ComposeUiText.Resource(R.string.compose_mms_error_service_unavailable),
                    isStatusError = true,
                    lastFailedAction = ComposeRetryAction.SEND,
                )
            }
        } else {
            sendSms(snapshot, recipientList)
        }
    }

    fun onAccessibilityRecommendedSendDelayMillisChanged(recommendedMillis: Long?) {
        accessibilityRecommendedSendDelayMillis = recommendedMillis
    }

    private fun onPendingSmsSendEntryChanged(entry: PendingSendDelayEntry<PendingSmsSendSnapshot>?) {
        _uiState.update { current ->
            if (entry == null) {
                current.copy(
                    pendingSmsSendCountdownSeconds = null,
                    isPendingSmsSendPaused = false,
                )
            } else {
                current.copy(
                    pendingSmsSendCountdownSeconds = entry.state.remainingSeconds,
                    isPendingSmsSendPaused = entry.state.isPaused,
                )
            }
        }
    }

    private fun sendSms(
        snapshot: ComposeUiState,
        recipientList: List<String>,
    ) {
        val payload =
            PendingSmsSendSnapshot(
                recipients = recipientList,
                body = snapshot.effectiveBodyWithSignature,
                subId = snapshot.selectedSubscriptionId,
                signatureContext = snapshot.toPendingSmsSendSignatureContext(),
            )
        val observedDelaySeconds =
            resolveAccessibleSmsSendDelaySeconds(
                baseDelaySeconds = snapshot.smsSendDelaySeconds,
                recommendedTimeoutMillis = accessibilityRecommendedSendDelayMillis,
            )
        if (observedDelaySeconds > 0) {
            startSmsSendCountdown(payload, observedDelaySeconds)
            return
        }
        val dao = appMetadataDao
        if (dao == null || hasLoadedSmsSendDelay) {
            dispatchSmsNow(payload)
            return
        }
        var resolvedPreferenceDelaySeconds = 0
        sendDelayCoordinator.startDeferred(
            payload = payload,
            resolveDelaySeconds = {
                val resolvedDelaySeconds =
                    withContext(ioDispatcher) {
                        runCatching { dao.getByKey(KEY_SMS_SEND_DELAY_SECONDS)?.metadataValue }
                            .onFailure { if (it is CancellationException) throw it }
                            .getOrNull()
                            ?.let(::parseSmsSendDelaySeconds)
                            ?: 0
                    }
                hasLoadedSmsSendDelay = true
                resolvedPreferenceDelaySeconds = resolvedDelaySeconds
                resolveAccessibleSmsSendDelaySeconds(
                    baseDelaySeconds = resolvedDelaySeconds,
                    recommendedTimeoutMillis = accessibilityRecommendedSendDelayMillis,
                )
            },
            onCountdownStarting = {
                _uiState.update {
                    it.copy(
                        smsSendDelaySeconds = resolvedPreferenceDelaySeconds,
                        statusMessage = null,
                        statusText = null,
                        isStatusError = false,
                        lastFailedAction = null,
                    )
                }
                persistDraftImmediately()
            },
            onImmediateDispatch = ::dispatchSmsNow,
        )
    }

    private fun startSmsSendCountdown(
        payload: PendingSmsSendSnapshot,
        delaySeconds: Int,
    ) {
        persistDraftImmediately()
        _uiState.update {
            it.copy(
                statusMessage = null,
                statusText = null,
                isStatusError = false,
                lastFailedAction = null,
            )
        }
        sendDelayCoordinator.start(payload = payload, delaySeconds = delaySeconds)
    }

    fun onTogglePausePendingSmsSend() {
        sendDelayCoordinator.togglePause()
    }

    fun onExtendPendingSmsSend(extraSeconds: Int = SEND_DELAY_EXTEND_SECONDS) {
        sendDelayCoordinator.extend(extraSeconds)
    }

    fun onCancelPendingSmsSend() {
        val claimed = sendDelayCoordinator.cancel()
        val hasPending = claimed != null || _uiState.value.isSendCountdownActive
        if (!hasPending) return
        _uiState.update {
            it.copy(
                pendingSmsSendCountdownSeconds = null,
                isPendingSmsSendPaused = false,
                isSending = false,
                statusMessage = null,
                statusText = ComposeUiText.Resource(R.string.compose_send_delay_cancelled_status),
                isStatusError = false,
                lastFailedAction = null,
            )
        }
    }

    fun onSendPendingSmsNow() {
        sendDelayCoordinator.sendNow()
    }

    /**
     * Flushes any active unpaused send-delay countdown immediately when leaving Compose (back
     * navigation or ViewModel disposal) so the user's message is never silently dropped. If the
     * countdown is paused, transmission is skipped and the persisted compose draft is preserved.
     * Atomic claiming prevents double-send across back click, countdown expiry, Send Now, and
     * [onCleared].
     */
    fun flushPendingSmsSendOnExit() {
        if (sendDelayCoordinator.flushOnExit() != SendDelayExitAction.NONE) {
            _uiState.update { it.copy(isSending = false) }
        }
    }

    private suspend fun flushUnpausedSmsSendOnExit(pending: PendingSmsSendSnapshot) {
        val result =
            runCatching {
                withContext(ioDispatcher) {
                    dispatchOutboundSmsPayload(pending)
                }
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()
        if (result is OutboundSmsResult.Sent) {
            runCatching { clearPersistedDraft(pending.recipients) }
                .onFailure { if (it is CancellationException) throw it }
        }
    }

    private suspend fun preservePausedComposeDraftOnExit() {
        runCatching { persistDraftSnapshot(_uiState.value) }
            .onFailure { if (it is CancellationException) throw it }
    }

    private fun dispatchSmsNow(payload: PendingSmsSendSnapshot) {
        _uiState.update {
            it.copy(
                pendingSmsSendCountdownSeconds = null,
                isPendingSmsSendPaused = false,
                isSending = true,
                statusMessage = null,
                statusText = null,
                isStatusError = false,
                lastFailedAction = null,
            )
        }
        viewModelScope.launch {
            executeOutboundSmsDispatch(payload)
        }
    }

    private suspend fun executeOutboundSmsDispatch(payload: PendingSmsSendSnapshot) {
        val result =
            withContext(ioDispatcher) {
                dispatchOutboundSmsPayload(payload)
            }
        val sentCompletion =
            if (result is OutboundSmsResult.Sent) {
                clearPersistedDraft(payload.recipients)
                withContext(ioDispatcher) {
                    existingConversationResolver.resolveSendCompletion(
                        recipientList = payload.recipients,
                        cachedExistingTarget = _uiState.value.existingConversationTarget,
                    )
                }
            } else {
                null
            }
        _uiState.update {
            ComposeViewModelHelpers.applySmsSubmissionResult(
                current = it,
                result = result,
                sentCompletion = sentCompletion,
            )
        }
    }

    private suspend fun dispatchOutboundSmsPayload(payload: PendingSmsSendSnapshot): OutboundSmsResult {
        val dao = appMetadataDao
        val signatureContext = payload.signatureContext
        if (payload.recipients.size <= 1 || dao == null || signatureContext == null) {
            return outboundSmsCustodyHandler.sendAndPersistSmsSuspend(
                recipients = payload.recipients,
                body = payload.body,
                subId = payload.subId,
            )
        }
        val recipientsByBody = LinkedHashMap<String, MutableList<String>>()
        for (recipient in payload.recipients) {
            val override =
                resolveConversationSignatureOverrideForRecipient(
                    recipient = recipient,
                    dao = dao,
                )
            val resolvedBody =
                signatureContext.toSmsBody(
                    conversationOverride = override,
                    subscriptionId = payload.subId,
                )
            recipientsByBody.getOrPut(resolvedBody) { ArrayList() }.add(recipient)
        }
        val results =
            recipientsByBody.map { (resolvedBody, groupedRecipients) ->
                outboundSmsCustodyHandler.sendAndPersistSmsSuspend(
                    recipients = groupedRecipients,
                    body = resolvedBody,
                    subId = payload.subId,
                )
            }
        return mergeOutboundSmsResults(
            results = results,
            fallbackSubId = payload.subId,
        )
    }

    override fun onCleared() {
        flushPendingSmsSendOnExit()
        super.onCleared()
    }

    private fun sendMms(
        snapshot: ComposeUiState,
        recipientList: List<String>,
    ) {
        val coordinator = mmsTransportCoordinator ?: return
        _uiState.update {
            it.copy(
                isSending = true,
                statusMessage = null,
                statusText = null,
                isStatusError = false,
                lastFailedAction = null,
            )
        }
        viewModelScope.launch {
            val outcome =
                withContext(ioDispatcher) {
                    ComposeViewModelHelpers.dispatchComposeMms(coordinator, mmsAttachmentUriLoader, snapshot, recipientList)
                }
            val sentCompletion =
                if (outcome is ComposeMmsDispatchOutcome.Submitted && outcome.result is MmsSubmissionResult.InFlight) {
                    clearPersistedDraft(recipientList)
                    withContext(ioDispatcher) {
                        existingConversationResolver.resolveSendCompletion(
                            recipientList = recipientList,
                            cachedExistingTarget = _uiState.value.existingConversationTarget,
                        )
                    }
                } else {
                    null
                }
            _uiState.update {
                ComposeViewModelHelpers.applyMmsDispatchOutcome(
                    current = it,
                    outcome = outcome,
                    sentCompletion = sentCompletion,
                )
            }
        }
    }
}

internal data class ScheduledMessageUpdateArgs(
    val scheduleUuid: String,
    val scheduledForEpochMillis: Long,
    val bodyText: String,
    val subId: Int?,
    val simLabel: String?,
    val nowEpochMillis: Long,
    val recurrenceRule: String?,
    val recurrenceEndEpochMillis: Long? = null,
    val recurrenceMaxOccurrences: Int? = null,
    val askBeforeSending: Boolean = false,
    val mmsSubject: String?,
    val updateMmsSubject: Boolean,
)

internal object ComposeScheduledEditHelpers {
    fun hydrateScheduledMessage(
        current: ComposeUiState,
        loaded: com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts,
    ): ComposeUiState {
        val (formattedRecipients, hydratedChips) = hydrateRecipients(loaded.message)
        val orderedAttachments = loaded.orderedAttachments
        val isMms =
            loaded.message.isMms ||
                orderedAttachments.isNotEmpty() ||
                !loaded.message.mmsSubject.isNullOrBlank() ||
                hydratedChips.size > 1
        val hydratedSubject =
            if (isMms) sanitizeMmsSubjectInput(loaded.message.mmsSubject.orEmpty()) else ""
        val hydratedAttachments = if (isMms) hydrateScheduledAttachments(orderedAttachments) else emptyList()
        val hydratedSubId = loaded.message.subId ?: current.selectedSubscriptionId
        val recurrenceRule = loaded.message.recurrenceRule
        return current
            .copy(
                recipients = formattedRecipients,
                selectedRecipients = hydratedChips,
                recipientQuery = "",
                body = loaded.message.bodyText,
                subject = hydratedSubject,
                isSubjectFieldVisible = isMms,
                pendingAttachments = emptyList(),
                scheduledMmsAttachments = hydratedAttachments,
                mmsBudget = null,
                isEditingScheduledMms = isMms,
                multiRecipientSendMode =
                    if (isMms && hydratedChips.size > 1) {
                        MultiRecipientSendMode.GROUP_MMS
                    } else {
                        current.multiRecipientSendMode
                    },
                selectedSubscriptionId = hydratedSubId,
                hasManualSimSelection = loaded.message.subId != null || current.hasManualSimSelection,
                editingScheduleUuid = loaded.message.scheduleUuid,
                selectedPreset = SchedulePresetOption.CUSTOM,
                customScheduledEpochMillis = loaded.message.scheduledForEpochMillis,
                selectedRecurrenceRule = recurrenceRule,
                selectedRecurrenceEndEpochMillis =
                    if (recurrenceRule == null) null else loaded.message.recurrenceEndEpochMillis,
                selectedRecurrenceMaxOccurrences =
                    if (recurrenceRule == null) null else loaded.message.recurrenceMaxOccurrences,
                scheduleAskBeforeSending = loaded.message.askBeforeSending,
                isSignatureEnabled = false,
                statusMessage = null,
                statusText = null,
            ).withCurrentScheduledEditBaseline()
    }

    private fun hydrateScheduledAttachments(
        orderedAttachments: List<com.mysmsapp.privatesms.core.database.ScheduledMessageAttachmentEntity>,
    ): List<ScheduledMmsAttachmentSummary> =
        orderedAttachments.map { attachment ->
            ScheduledMmsAttachmentSummary(
                attachmentUuid = attachment.attachmentUuid,
                contentType = attachment.contentType,
                displayName = attachment.displayName,
                plaintextByteSize = attachment.plaintextByteSize,
            )
        }

    private fun ComposeUiState.withCurrentScheduledEditBaseline(): ComposeUiState =
        copy(
            scheduledEditBaseline =
                ScheduledEditBaseline(
                    body = body,
                    subject = subject,
                    selectedSubscriptionId = selectedSubscriptionId,
                    customScheduledEpochMillis = customScheduledEpochMillis,
                    selectedRecurrenceRule = selectedRecurrenceRule,
                    selectedRecurrenceEndEpochMillis = selectedRecurrenceEndEpochMillis,
                    selectedRecurrenceMaxOccurrences = selectedRecurrenceMaxOccurrences,
                    scheduleAskBeforeSending = scheduleAskBeforeSending,
                ),
        )

    private fun hydrateRecipients(
        message: com.mysmsapp.privatesms.core.database.ScheduledMessageEntity,
    ): Pair<String, List<SelectedRecipientChip>> {
        val resolvedRecipients = message.resolvedRecipients()
        val chips =
            if (resolvedRecipients.isNotEmpty()) {
                resolvedRecipients.fold(emptyList<SelectedRecipientChip>()) { acc, address ->
                    ComposeRecipientChipHelpers.addChipIfAbsent(
                        acc,
                        SelectedRecipientChip(phoneNumber = address),
                    )
                }
            } else {
                ComposeRecipientChipHelpers.parseChipsFromString(message.recipientAddress)
            }
        val formatted =
            if (chips.isNotEmpty()) {
                ComposeRecipientChipHelpers.formatRecipientsString(chips, "")
            } else {
                message.recipientAddress
            }
        return formatted to chips
    }

    @Suppress("LongParameterList")
    fun buildUpdateArgs(
        editingUuid: String,
        snapshot: ComposeUiState,
        effectiveSubId: Int?,
        simLabel: String?,
        scheduledEpochMillis: Long,
        nowEpochMillis: Long,
    ): ScheduledMessageUpdateArgs =
        ScheduledMessageUpdateArgs(
            scheduleUuid = editingUuid,
            scheduledForEpochMillis = scheduledEpochMillis,
            bodyText =
                if (snapshot.isMmsMode) {
                    snapshot.effectiveBodyWithSignature
                } else {
                    snapshot.smsBodyWithSignature
                },
            subId = effectiveSubId,
            simLabel = simLabel,
            nowEpochMillis = nowEpochMillis,
            recurrenceRule = snapshot.selectedRecurrenceRule,
            recurrenceEndEpochMillis =
                if (snapshot.selectedRecurrenceRule == null) null else snapshot.selectedRecurrenceEndEpochMillis,
            recurrenceMaxOccurrences =
                if (snapshot.selectedRecurrenceRule == null) null else snapshot.selectedRecurrenceMaxOccurrences,
            askBeforeSending = snapshot.scheduleAskBeforeSending,
            mmsSubject = snapshot.normalizedSubject,
            updateMmsSubject = snapshot.isMmsMode,
        )

    @Suppress("LongParameterList")
    suspend fun updateScheduledMessageInLedger(
        dispatcher: ScheduledSmsRadioDispatcher?,
        editingUuid: String,
        snapshot: ComposeUiState,
        effectiveSubId: Int?,
        simLabel: String?,
        scheduledEpochMillis: Long,
        nowEpochMillis: Long,
        updateScheduledMessageAction:
            (suspend (ScheduledMessageUpdateArgs) -> com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts?)?,
    ): Boolean {
        val args =
            buildUpdateArgs(
                editingUuid = editingUuid,
                snapshot = snapshot,
                effectiveSubId = effectiveSubId,
                simLabel = simLabel,
                scheduledEpochMillis = scheduledEpochMillis,
                nowEpochMillis = nowEpochMillis,
            )
        val updated =
            if (updateScheduledMessageAction != null) {
                updateScheduledMessageAction(args)
            } else {
                requireNotNull(dispatcher).updateScheduledMessage(
                    scheduleUuid = args.scheduleUuid,
                    scheduledForEpochMillis = args.scheduledForEpochMillis,
                    bodyText = args.bodyText,
                    subId = args.subId,
                    updateSubId = true,
                    simLabel = args.simLabel,
                    nowEpochMillis = args.nowEpochMillis,
                    recurrenceRule = args.recurrenceRule,
                    updateRecurrenceRule = true,
                    recurrenceEndEpochMillis = args.recurrenceEndEpochMillis,
                    recurrenceMaxOccurrences = args.recurrenceMaxOccurrences,
                    updateRecurrenceEndRules = true,
                    askBeforeSending = args.askBeforeSending,
                    updateAskBeforeSending = true,
                    mmsSubject = args.mmsSubject,
                    updateMmsSubject = args.updateMmsSubject,
                )
            }
        return updated != null
    }
}

@Suppress("LongParameterList")
private fun buildScheduledMessageCreateArgs(
    recipientList: List<String>,
    snapshot: ComposeUiState,
    effectiveSubId: Int?,
    simLabel: String?,
    scheduledEpochMillis: Long,
    nowEpochMillis: Long,
): ComposeViewModel.ScheduledMessageCreateArgs =
    ComposeViewModel.ScheduledMessageCreateArgs(
        recipientList = recipientList,
        bodyText =
            if (snapshot.isMmsMode) {
                snapshot.effectiveBodyWithSignature
            } else {
                snapshot.smsBodyWithSignature
            },
        isMms = snapshot.isMmsMode,
        mmsSubject = snapshot.normalizedSubject,
        attachments = snapshot.pendingAttachments,
        subId = effectiveSubId,
        simLabel = simLabel,
        scheduledForEpochMillis = scheduledEpochMillis,
        nowEpochMillis = nowEpochMillis,
        askBeforeSending = snapshot.scheduleAskBeforeSending,
    )

internal object ComposeViewModelHelpers {
    @Suppress("LongParameterList")
    fun buildInitialUiState(
        capabilitySnapshot: SystemCapabilitySnapshot,
        contactsResolver: ContactsResolver,
        initialRecipients: String,
        initialBody: String,
        initialScheduleUuid: String?,
        initialOpenScheduleSheet: Boolean,
    ): ComposeUiState {
        val initialSimState =
            DualSimSelectionState().refresh(
                hasReadPhoneStatePermission = capabilitySnapshot.hasReadPhoneStatePermission,
                availableSims = capabilitySnapshot.availableSims,
            )
        val canOpenSheetImmediately =
            initialOpenScheduleSheet &&
                initialRecipients.isNotBlank() &&
                initialBody.isNotBlank()
        val initialChips = ComposeRecipientChipHelpers.parseChipsFromString(initialRecipients)
        return ComposeUiState(
            recipients = initialRecipients,
            selectedRecipients = initialChips,
            recipientQuery = "",
            body = initialBody,
            isSmsRoleHeld = capabilitySnapshot.isSmsRoleHeld,
            availableSims = initialSimState.availableSims,
            selectedSubscriptionId = initialSimState.selectedSubscriptionId,
            hasReadPhoneStatePermission = initialSimState.hasReadPhoneStatePermission,
            hasReadContactsPermission = contactsResolver.hasReadContactsPermission(),
            editingScheduleUuid = initialScheduleUuid,
            showScheduleSheet = canOpenSheetImmediately,
            canScheduleExactAlarms = capabilitySnapshot.canScheduleExactAlarms,
            isSignatureEnabled = initialScheduleUuid == null,
        )
    }

    fun adjustCustomSchedule(
        current: ComposeUiState,
        nowEpochMillis: Long,
        deltaDays: Long,
        deltaMinutes: Long,
    ): ComposeUiState {
        val validated =
            SharedSchedulePresetValidator.adjustCustomSchedule(
                currentCustomEpochMillis = current.customScheduledEpochMillis,
                deltaDays = deltaDays,
                deltaMinutes = deltaMinutes,
                nowEpochMillis = nowEpochMillis,
            )
        return current.copy(
            selectedPreset = validated.selectedPreset.toComposePreset(),
            customScheduledEpochMillis = validated.customScheduledEpochMillis,
            scheduleValidationError = null,
            scheduleValidationErrorText =
                validated.validationErrorRes?.let { ComposeUiText.Resource(it) },
        )
    }

    fun applyScheduleOutcome(
        current: ComposeUiState,
        succeeded: Boolean,
        scheduledEpochMillis: Long,
        isEditing: Boolean,
        errorMessage: String? = null,
    ): ComposeUiState =
        if (succeeded) {
            val formatted = ScheduleSendTimeCalculator.formatDateTime(scheduledEpochMillis)
            val confirmation =
                ComposeUiText.Resource(
                    resId =
                        if (isEditing) {
                            R.string.compose_schedule_updated_confirmation
                        } else {
                            R.string.compose_schedule_created_confirmation
                        },
                    args = listOf(formatted),
                )
            current.copy(
                isSending = false,
                scheduledSuccessfully = true,
                isDraftSaved = false,
                pendingAttachments = emptyList(),
                scheduledMmsAttachments = emptyList(),
                subject = "",
                isSubjectFieldVisible = false,
                subjectRemovalUndoEvent = null,
                scheduledConfirmationMessage = null,
                scheduledConfirmationText = confirmation,
                statusMessage = null,
                statusText = confirmation,
                isStatusError = false,
                lastFailedAction = null,
            )
        } else {
            val defaultErrorRes =
                if (isEditing) {
                    R.string.compose_schedule_update_failed_error
                } else {
                    R.string.compose_schedule_failed_error
                }
            current.copy(
                isSending = false,
                scheduledSuccessfully = false,
                statusMessage = errorMessage,
                statusText =
                    if (errorMessage == null) {
                        ComposeUiText.Resource(defaultErrorRes)
                    } else {
                        null
                    },
                isStatusError = true,
                lastFailedAction = if (isEditing) null else ComposeRetryAction.SCHEDULE,
            )
        }

    fun applySmsSubmissionResult(
        current: ComposeUiState,
        result: OutboundSmsResult,
        sentCompletion: ComposeSendCompletion? = null,
    ): ComposeUiState =
        when (result) {
            is OutboundSmsResult.Sent -> {
                val confirmation = ComposeUiText.Resource(R.string.compose_default_sent_confirmation)
                current.copy(
                    isSending = false,
                    sentSuccessfully = true,
                    sentConfirmationMessage = null,
                    sentConfirmationText = confirmation,
                    sentCompletion = sentCompletion,
                    isDraftSaved = false,
                    forceSmsForLongDraft = false,
                    statusMessage = null,
                    statusText = confirmation,
                    isStatusError = false,
                    lastFailedAction = null,
                )
            }
            is OutboundSmsResult.Failed ->
                current.copy(
                    isSending = false,
                    sentSuccessfully = false,
                    sentConfirmationMessage = null,
                    sentConfirmationText = null,
                    sentCompletion = null,
                    statusMessage = null,
                    statusText = ComposeUiText.Resource(R.string.compose_sms_send_failed_error),
                    isStatusError = true,
                    lastFailedAction = ComposeRetryAction.SEND,
                )
        }

    @Suppress("LongParameterList")
    suspend fun scheduleRecipientsInLedger(
        dispatcher: ScheduledSmsRadioDispatcher?,
        recipientList: List<String>,
        snapshot: ComposeUiState,
        effectiveSubId: Int?,
        simLabel: String?,
        scheduledEpochMillis: Long,
        nowEpochMillis: Long,
        contactsResolver: ContactsResolver = EmptyContactsResolver,
        attachmentUriLoader: MmsAttachmentUriLoader? = null,
        updateScheduledMessageAction:
            (suspend (ScheduledMessageUpdateArgs) -> com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts?)? =
            null,
        createScheduledMessageAction: (suspend (ComposeViewModel.ScheduledMessageCreateArgs) -> Boolean)? = null,
        resolveSmsBodyForRecipient: (suspend (String) -> String)? = null,
    ): Boolean {
        val editingUuid = snapshot.editingScheduleUuid?.takeIf { it.isNotBlank() }
        if (editingUuid != null) {
            return ComposeScheduledEditHelpers.updateScheduledMessageInLedger(
                dispatcher = dispatcher,
                editingUuid = editingUuid,
                snapshot = snapshot,
                effectiveSubId = effectiveSubId,
                simLabel = simLabel,
                scheduledEpochMillis = scheduledEpochMillis,
                nowEpochMillis = nowEpochMillis,
                updateScheduledMessageAction = updateScheduledMessageAction,
            )
        }
        if (createScheduledMessageAction != null) {
            return createScheduledMessageAction(
                buildScheduledMessageCreateArgs(
                    recipientList = recipientList,
                    snapshot = snapshot,
                    effectiveSubId = effectiveSubId,
                    simLabel = simLabel,
                    scheduledEpochMillis = scheduledEpochMillis,
                    nowEpochMillis = nowEpochMillis,
                ),
            )
        }
        val activeDispatcher = requireNotNull(dispatcher)
        if (snapshot.isMmsMode) {
            scheduleMmsMessageInLedger(
                dispatcher = activeDispatcher,
                recipientList = recipientList,
                snapshot = snapshot,
                effectiveSubId = effectiveSubId,
                simLabel = simLabel,
                scheduledEpochMillis = scheduledEpochMillis,
                nowEpochMillis = nowEpochMillis,
                contactsResolver = contactsResolver,
                attachmentUriLoader = attachmentUriLoader,
            )
            return true
        }
        scheduleSmsRecipientsInLedger(
            dispatcher = activeDispatcher,
            recipientList = recipientList,
            snapshot = snapshot,
            effectiveSubId = effectiveSubId,
            simLabel = simLabel,
            scheduledEpochMillis = scheduledEpochMillis,
            nowEpochMillis = nowEpochMillis,
            contactsResolver = contactsResolver,
            resolveSmsBodyForRecipient = resolveSmsBodyForRecipient,
        )
        return true
    }

    @Suppress("LongParameterList")
    private suspend fun scheduleSmsRecipientsInLedger(
        dispatcher: ScheduledSmsRadioDispatcher,
        recipientList: List<String>,
        snapshot: ComposeUiState,
        effectiveSubId: Int?,
        simLabel: String?,
        scheduledEpochMillis: Long,
        nowEpochMillis: Long,
        contactsResolver: ContactsResolver,
        resolveSmsBodyForRecipient: (suspend (String) -> String)? = null,
    ) {
        val recurrenceEndEpochMillis =
            if (snapshot.selectedRecurrenceRule == null) null else snapshot.selectedRecurrenceEndEpochMillis
        val recurrenceMaxOccurrences =
            if (snapshot.selectedRecurrenceRule == null) null else snapshot.selectedRecurrenceMaxOccurrences
        recipientList.forEach { recipient ->
            val resolvedDisplayName = resolveRecipientDisplayName(contactsResolver, recipient)
            val resolvedBodyText =
                if (recipientList.size > 1 && resolveSmsBodyForRecipient != null) {
                    resolveSmsBodyForRecipient(recipient)
                } else {
                    snapshot.smsBodyWithSignature
                }
            dispatcher.scheduleMessage(
                scheduleUuid = UUID.randomUUID().toString(),
                conversationId = 0L,
                recipientAddress = recipient,
                recipientDisplayName = resolvedDisplayName,
                bodyText = resolvedBodyText,
                subId = effectiveSubId,
                simLabel = simLabel,
                scheduledForEpochMillis = scheduledEpochMillis,
                nowEpochMillis = nowEpochMillis,
                recurrenceRule = snapshot.selectedRecurrenceRule,
                recurrenceEndEpochMillis = recurrenceEndEpochMillis,
                recurrenceMaxOccurrences = recurrenceMaxOccurrences,
                askBeforeSending = snapshot.scheduleAskBeforeSending,
            )
        }
    }

    @Suppress("LongParameterList")
    private suspend fun scheduleMmsMessageInLedger(
        dispatcher: ScheduledSmsRadioDispatcher,
        recipientList: List<String>,
        snapshot: ComposeUiState,
        effectiveSubId: Int?,
        simLabel: String?,
        scheduledEpochMillis: Long,
        nowEpochMillis: Long,
        contactsResolver: ContactsResolver,
        attachmentUriLoader: MmsAttachmentUriLoader?,
    ) {
        val displayName =
            recipientList
                .map { resolveRecipientDisplayName(contactsResolver, it) }
                .joinToString(", ")
        dispatcher.scheduleMmsMessage(
            scheduleUuid = UUID.randomUUID().toString(),
            conversationId = 0L,
            recipientAddresses = recipientList,
            recipientDisplayName = displayName,
            bodyText = snapshot.effectiveBodyWithSignature,
            mmsSubject = snapshot.normalizedSubject,
            attachments = snapshot.pendingAttachments,
            attachmentUriLoader = attachmentUriLoader,
            subId = effectiveSubId,
            simLabel = simLabel,
            scheduledForEpochMillis = scheduledEpochMillis,
            nowEpochMillis = nowEpochMillis,
            recurrenceRule = snapshot.selectedRecurrenceRule,
            recurrenceEndEpochMillis =
                if (snapshot.selectedRecurrenceRule == null) null else snapshot.selectedRecurrenceEndEpochMillis,
            recurrenceMaxOccurrences =
                if (snapshot.selectedRecurrenceRule == null) null else snapshot.selectedRecurrenceMaxOccurrences,
            askBeforeSending = snapshot.scheduleAskBeforeSending,
        )
    }

    private suspend fun resolveRecipientDisplayName(
        contactsResolver: ContactsResolver,
        recipient: String,
    ): String =
        contactsResolver
            .lookupByPhoneNumber(recipient)
            ?.displayName
            ?.takeIf { it.isNotBlank() }
            ?: recipient

    suspend fun dispatchComposeMms(
        coordinator: MmsTransportCoordinator,
        loader: MmsAttachmentUriLoader?,
        snapshot: ComposeUiState,
        recipientList: List<String>,
    ): ComposeMmsDispatchOutcome {
        val inputs =
            when (val loadResult = loadMmsAttachmentsStrict(snapshot.pendingAttachments, loader)) {
                is StrictMmsAttachmentLoadResult.Unreadable ->
                    return ComposeMmsDispatchOutcome.UnreadableAttachments(
                        loadResult.toUiText(),
                    )
                is StrictMmsAttachmentLoadResult.Loaded -> loadResult.inputs
            }
        val effectiveSubId =
            if (snapshot.selectedSubscriptionId >= 0) {
                snapshot.selectedSubscriptionId
            } else {
                SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
            }
        val result =
            coordinator.sendMultimediaMessageSuspend(
                OutboundMmsRequest(
                    recipients = recipientList,
                    textBody = snapshot.effectiveBodyWithSignature.takeIf { it.isNotBlank() },
                    attachments = inputs,
                    subject = snapshot.normalizedSubject,
                    subscriptionId = effectiveSubId,
                ),
            )
        return ComposeMmsDispatchOutcome.Submitted(result)
    }

    fun applyMmsDispatchOutcome(
        current: ComposeUiState,
        outcome: ComposeMmsDispatchOutcome,
        sentCompletion: ComposeSendCompletion? = null,
    ): ComposeUiState =
        when (outcome) {
            is ComposeMmsDispatchOutcome.UnreadableAttachments ->
                current.copy(
                    isSending = false,
                    sentSuccessfully = false,
                    sentConfirmationMessage = null,
                    sentConfirmationText = null,
                    sentCompletion = null,
                    statusMessage = null,
                    statusText = outcome.errorText,
                    isStatusError = true,
                    lastFailedAction = ComposeRetryAction.SEND,
                )
            is ComposeMmsDispatchOutcome.Submitted ->
                when (val result = outcome.result) {
                    is MmsSubmissionResult.InFlight -> {
                        val confirmation = ComposeUiText.Resource(R.string.compose_mms_sent_confirmation)
                        current.copy(
                            isSending = false,
                            sentSuccessfully = true,
                            sentConfirmationMessage = null,
                            sentConfirmationText = confirmation,
                            sentCompletion = sentCompletion,
                            isDraftSaved = false,
                            subject = "",
                            isSubjectFieldVisible = false,
                            subjectRemovalUndoEvent = null,
                            forceSmsForLongDraft = false,
                            pendingAttachments = emptyList(),
                            mmsBudget = null,
                            statusMessage = null,
                            statusText = confirmation,
                            isStatusError = false,
                            lastFailedAction = null,
                        )
                    }
                    is MmsSubmissionResult.Rejected ->
                        current.copy(
                            isSending = false,
                            sentSuccessfully = false,
                            sentConfirmationMessage = null,
                            sentConfirmationText = null,
                            sentCompletion = null,
                            statusMessage = null,
                            statusText = ComposeMmsErrorMapper.toUiText(result.error.code),
                            isStatusError = true,
                            lastFailedAction = ComposeRetryAction.SEND,
                        )
                }
        }
}

internal sealed interface ComposeMmsDispatchOutcome {
    data class UnreadableAttachments(
        val errorText: ComposeUiText,
    ) : ComposeMmsDispatchOutcome

    data class Submitted(
        val result: MmsSubmissionResult,
    ) : ComposeMmsDispatchOutcome
}

private fun dispatchPendingContactPickAction(
    granted: Boolean,
    action: PendingContactPickAction,
    onPickRecipientContact: () -> Unit,
    onAttachContactVCard: () -> Unit,
    onInsertContactText: () -> Unit,
) {
    if (!granted) return
    when (action) {
        PendingContactPickAction.ADD_RECIPIENT -> onPickRecipientContact()
        PendingContactPickAction.ATTACH_VCARD -> onAttachContactVCard()
        PendingContactPickAction.INSERT_TEXT -> onInsertContactText()
        PendingContactPickAction.NONE -> Unit
    }
}

private suspend fun attachPickedContactVCard(
    context: android.content.Context,
    contactUri: Uri,
    vcardAttachError: String,
    viewModel: ComposeViewModel,
) {
    val vcardUri =
        withContext(Dispatchers.IO) {
            resolveContactVCardUri(context, contactUri)
        }
    if (vcardUri != null) {
        viewModel.stageSharedAttachmentUris(listOf(vcardUri))
    } else {
        viewModel.onAttachContactVCardError(vcardAttachError)
    }
}

@Composable
fun ComposeRoute(
    viewModel: ComposeViewModel,
    initialRecipients: String = "",
    initialBody: String = "",
    onBackClick: () -> Unit,
    onMessageSent: (String) -> Unit = { onBackClick() },
    onMessageScheduled: (String) -> Unit = { onMessageSent(it) },
    initialAttachmentUris: List<String> = emptyList(),
    onMessageSentWithConfirmation: ((String) -> Unit)? = null,
    onMessageSentCompletion: ((ComposeSendCompletion) -> Unit)? = null,
    onOpenExistingConversation: ((ComposeExistingConversationTarget) -> Unit)? = null,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val defaultSentConfirmation = stringResource(R.string.compose_default_sent_confirmation)
    val defaultScheduledConfirmation = stringResource(R.string.compose_default_scheduled_confirmation)

    LaunchedEffect(initialRecipients, initialBody, initialAttachmentUris) {
        applyInitialComposeRouteInputs(
            viewModel = viewModel,
            uiState = uiState,
            initialRecipients = initialRecipients,
            initialBody = initialBody,
            initialAttachmentUris = initialAttachmentUris,
        )
    }

    LifecycleResumeEffect(Unit) {
        viewModel.refreshRoleState()
        onPauseOrDispose {
            viewModel.persistDraftImmediately()
        }
    }

    ObserveComposeCompletionEffects(
        uiState = uiState,
        defaultSentConfirmation = defaultSentConfirmation,
        defaultScheduledConfirmation = defaultScheduledConfirmation,
        onMessageSent = onMessageSent,
        onMessageSentWithConfirmation = onMessageSentWithConfirmation,
        onMessageScheduled = onMessageScheduled,
        onMessageSentCompletion = onMessageSentCompletion,
    )

    var showDiscardScheduledEditsDialog by rememberSaveable(uiState.editingScheduleUuid) { mutableStateOf(false) }
    val exitCompose: () -> Unit = {
        viewModel.flushPendingSmsSendOnExit()
        onBackClick()
    }
    val requestExitCompose: () -> Unit = {
        if (uiState.hasUnsavedScheduledEdits) {
            showDiscardScheduledEditsDialog = true
        } else {
            exitCompose()
        }
    }
    BackHandler(enabled = uiState.hasUnsavedScheduledEdits) {
        showDiscardScheduledEditsDialog = true
    }

    var pendingContactPickAction by rememberSaveable { mutableStateOf(PendingContactPickAction.NONE) }
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current
    val accessibilityManager = LocalAccessibilityManager.current
    val baseSendDelayMillis = uiState.smsSendDelaySeconds.toLong() * DEFAULT_SMS_SEND_DELAY_TICK_MS
    val recommendedSendDelayMillis =
        remember(accessibilityManager, baseSendDelayMillis) {
            if (baseSendDelayMillis > 0L) {
                accessibilityManager?.calculateRecommendedTimeoutMillis(
                    originalTimeoutMillis = baseSendDelayMillis,
                    containsIcons = false,
                    containsText = true,
                    containsControls = true,
                )
            } else {
                null
            }
        }
    LaunchedEffect(viewModel, recommendedSendDelayMillis) {
        viewModel.onAccessibilityRecommendedSendDelayMillisChanged(recommendedSendDelayMillis)
    }
    val vcardAttachError = stringResource(R.string.compose_attach_vcard_error)

    val phoneStatePermissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            viewModel.onSimPermissionResult(granted)
        }

    val smsRoleLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult(),
        ) {
            viewModel.refreshRoleState()
        }

    val pickContactLauncher =
        rememberLauncherForActivityResult(
            contract = remember { PickPhoneDataUriContract() },
        ) { uri ->
            viewModel.onPickedContactUri(uri)
        }

    val attachContactVCardLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.PickContact(),
        ) { contactUri ->
            if (contactUri != null) {
                coroutineScope.launch {
                    attachPickedContactVCard(
                        context = context,
                        contactUri = contactUri,
                        vcardAttachError = vcardAttachError,
                        viewModel = viewModel,
                    )
                }
            }
        }

    val insertContactTextLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.PickContact(),
        ) { contactUri ->
            viewModel.onPickedContactForTextInsert(contactUri)
        }

    val contactsPermissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            viewModel.onContactsPermissionResult(granted)
            val action = pendingContactPickAction
            pendingContactPickAction = PendingContactPickAction.NONE
            dispatchPendingContactPickAction(
                granted = granted,
                action = action,
                onPickRecipientContact = { viewModel.onOpenContactPickerSheet() },
                onAttachContactVCard = { attachContactVCardLauncher.launch(null) },
                onInsertContactText = { insertContactTextLauncher.launch(null) },
            )
        }

    val visualMediaPickerLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = COMPOSE_MAX_MULTI_MEDIA_ITEMS),
        ) { uris ->
            if (uris.isNotEmpty()) {
                takeBestEffortPersistableReadGrants(context.contentResolver, uris)
                viewModel.stageSharedAttachmentUris(uris)
            }
        }

    val documentPickerLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri != null) {
                takeBestEffortPersistableReadGrants(context.contentResolver, listOf(uri))
                viewModel.onAddAttachment(uri)
            }
        }

    val voiceTypingLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            VoiceTypingSupport.extractSpokenText(result.resultCode, result.data)?.let { spoken ->
                viewModel.onVoiceTypingTextRecognized(spoken)
            }
        }

    val voiceTypingPrompt = stringResource(R.string.compose_voice_typing_prompt)
    val voiceTypingUnavailableHint = stringResource(R.string.compose_voice_typing_unavailable_hint)
    val launchContactPicker: () -> Unit = {
        pendingContactPickAction = PendingContactPickAction.ADD_RECIPIENT
        if (uiState.hasReadContactsPermission) {
            viewModel.onOpenContactPickerSheet()
        } else {
            viewModel.onRequestContactsPermissionRationale()
        }
    }
    val launchAttachContactVCardPicker: () -> Unit = {
        if (uiState.hasReadContactsPermission) {
            attachContactVCardLauncher.launch(null)
        } else {
            pendingContactPickAction = PendingContactPickAction.ATTACH_VCARD
            viewModel.onRequestContactsPermissionRationale()
        }
    }
    val launchInsertContactTextPicker: () -> Unit = {
        if (uiState.hasReadContactsPermission) {
            insertContactTextLauncher.launch(null)
        } else {
            pendingContactPickAction = PendingContactPickAction.INSERT_TEXT
            viewModel.onRequestContactsPermissionRationale()
        }
    }

    ComposeScreen(
        uiState = uiState,
        onRecipientsChanged = viewModel::onRecipientsChanged,
        onRecipientQueryChanged = viewModel::onRecipientQueryChanged,
        onCommitRecipientQuery = viewModel::onCommitRecipientQuery,
        onRemoveRecipientChip = viewModel::onRemoveRecipientChip,
        onBodyChanged = viewModel::onBodyChanged,
        onPickContactClick = launchContactPicker,
        onOpenSystemContactsClick = launchContactPicker,
        onAllowContactsClick = {
            pendingContactPickAction = PendingContactPickAction.NONE
            contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
        },
        onOpenContactsSettingsClick = { context.openAppDetailsSettings() },
        onSelectContactSuggestion = viewModel::onSelectContactSuggestion,
        onConfirmContactsPermissionRequest = {
            viewModel.dismissContactsPermissionRationale()
            if (pendingContactPickAction == PendingContactPickAction.NONE) {
                pendingContactPickAction = PendingContactPickAction.ADD_RECIPIENT
            }
            contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
        },
        onDismissContactsPermissionRationale = {
            pendingContactPickAction = PendingContactPickAction.NONE
            viewModel.dismissContactsPermissionRationale()
        },
        onUseSystemContactPickerFallback =
            MultiSelectContactPickerHelpers.resolveSystemContactPickerFallback(
                isAddRecipientAction = pendingContactPickAction == PendingContactPickAction.ADD_RECIPIENT,
            ) {
                pendingContactPickAction = PendingContactPickAction.NONE
                viewModel.dismissContactsPermissionRationale()
                SafeActivityLauncher.launchActivityResult {
                    pickContactLauncher.launch(Unit)
                }
            },
        onDismissContactPickerSheet = viewModel::onDismissContactPickerSheet,
        onContactPickerSearchQueryChanged = viewModel::onContactPickerSearchQueryChanged,
        onToggleContactPickerSelection = viewModel::onToggleContactPickerSelection,
        onToggleContactPickerGroupExpanded = viewModel::onToggleContactPickerGroupExpanded,
        onConfirmMultiSelectContacts = viewModel::onApplyMultiSelectContacts,
        onSelectMultiNumberContact = viewModel::onSelectMultiNumberContact,
        onDismissMultiNumberContactDialog = viewModel::dismissMultiNumberContactDialog,
        onAttachVisualMediaClick = {
            visualMediaPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
            )
        },
        onAttachContactClick = launchAttachContactVCardPicker,
        onInsertContactTextClick = launchInsertContactTextPicker,
        onAttachDocumentClick = {
            documentPickerLauncher.launch(
                arrayOf("audio/*", "text/x-vcard", "text/vcard", "application/pdf"),
            )
        },
        onRemoveAttachment = viewModel::onRemoveAttachment,
        onEditStagedPhoto = viewModel::editStagedPhotoAttachment,
        openAttachmentInputStream = viewModel::openStagedAttachmentInputStream,
        onSelectSim = viewModel::onSelectSim,
        onSendSimSelected = viewModel::onSendSimSelected,
        onDismissSendSimPickerSheet = viewModel::onDismissSendSimPickerSheet,
        onRequestSimPermissionRationale = viewModel::onRequestSimPermissionRationale,
        onConfirmSimPermissionRequest = {
            viewModel.dismissSimPermissionRationale()
            phoneStatePermissionLauncher.launch(Manifest.permission.READ_PHONE_STATE)
        },
        onDismissSimPermissionRationale = viewModel::dismissSimPermissionRationale,
        onSendClick = viewModel::onSendClicked,
        onScheduleClick = viewModel::onOpenScheduleSheet,
        onDismissScheduleSheet = viewModel::onDismissScheduleSheet,
        onSelectSchedulePreset = viewModel::onSelectSchedulePreset,
        onAdjustCustomSchedule = viewModel::onAdjustCustomSchedule,
        onSetCustomScheduleEpochMillis = viewModel::onSetCustomScheduleEpochMillis,
        onSelectScheduleRecurrenceRule = viewModel::onSelectScheduleRecurrenceRule,
        onSelectScheduleRecurrenceEndEpochMillis = viewModel::onSelectScheduleRecurrenceEndEpochMillis,
        onSelectScheduleRecurrenceMaxOccurrences = viewModel::onSelectScheduleRecurrenceMaxOccurrences,
        onToggleScheduleAskBeforeSending = viewModel::onToggleScheduleAskBeforeSending,
        onConfirmScheduleClick = viewModel::onConfirmScheduleClicked,
        onRequestDefaultSmsRoleClick = {
            val result =
                SafeActivityLauncher.launchActivityResult {
                    smsRoleLauncher.launch(viewModel.buildRequestSmsRoleIntent())
                }
            if (!result.isSuccess) {
                viewModel.onDefaultSmsRoleRequestUnavailable()
            }
        },
        onRetryStatusActionClick = viewModel::onRetryStatusAction,
        onBackClick = requestExitCompose,
        onOpenExistingConversation =
            buildComposeExistingConversationClickHandler(
                coroutineScope = coroutineScope,
                viewModel = viewModel,
                onOpenExistingConversation = onOpenExistingConversation,
            ),
        onDismissAttachmentValidationError = viewModel::dismissAttachmentValidationError,
        onToggleSignatureEnabled = viewModel::setSignatureEnabled,
        onToggleSimpleCharacters = viewModel::setSimpleCharactersEnabled,
        onSelectMultiRecipientSendMode = viewModel::setMultiRecipientSendMode,
        onInsertQuickReplyTemplate = viewModel::onInsertQuickReplyTemplate,
        onAddQuickReplyTemplate = viewModel::onAddQuickReplyTemplate,
        onEditQuickReplyTemplate = viewModel::onEditQuickReplyTemplate,
        onDeleteQuickReplyTemplate = viewModel::onDeleteQuickReplyTemplate,
        onReorderQuickReplyTemplate = viewModel::onReorderQuickReplyTemplate,
        onResetQuickReplyTemplates = viewModel::onResetQuickReplyTemplatesToDefaults,
        onRetryQuickReplyMutation = viewModel::onRetryQuickReplyMutation,
        onDismissQuickReplyError = viewModel::onDismissQuickReplyError,
        onVoiceTypingClick = {
            VoiceTypingSupport.launchVoiceTyping(
                context = context,
                prompt = voiceTypingPrompt,
                launchIntent = { speechIntent -> voiceTypingLauncher.launch(speechIntent) },
                onUnavailable = { viewModel.onVoiceTypingUnavailable(voiceTypingUnavailableHint) },
            )
        },
        onDismissVoiceTypingHint = viewModel::dismissVoiceTypingHint,
        onToggleSubjectField = viewModel::onToggleSubjectFieldVisibility,
        onSubjectChanged = viewModel::onSubjectChanged,
        onUndoRemoveSubject = viewModel::onUndoRemoveSubject,
        onConsumeSubjectRemovalUndoEvent = viewModel::onConsumeSubjectRemovalUndoEvent,
        onForceSmsForLongDraftClick = viewModel::onForceSmsForLongDraftClicked,
        onCancelPendingSmsSend = viewModel::onCancelPendingSmsSend,
        onSendPendingSmsNow = viewModel::onSendPendingSmsNow,
        onTogglePausePendingSmsSend = viewModel::onTogglePausePendingSmsSend,
        onExtendPendingSmsSend = { viewModel.onExtendPendingSmsSend() },
        onOpenRecipientGroupsClick = viewModel::onOpenRecipientGroupsSheet,
        onDismissRecipientGroupsSheet = viewModel::onDismissRecipientGroupsSheet,
        onSelectContactLabelGroup = viewModel::onApplyContactLabelGroup,
        onSelectSavedRecipientList = viewModel::onApplySavedRecipientList,
        onOpenSaveListDialog = { viewModel.onOpenSaveListDialog() },
        onRenameSavedRecipientList = { savedList -> viewModel.onOpenSaveListDialog(targetListId = savedList.id) },
        onOverwriteSavedRecipientList = { savedList -> viewModel.onOverwriteSavedRecipientList(savedList.id) },
        onDeleteSavedRecipientList = { savedList -> viewModel.onDeleteSavedRecipientList(savedList.id) },
        onUndoDeleteSavedRecipientList = viewModel::onUndoDeleteSavedRecipientList,
        onConsumeSavedRecipientListSheetFeedback = viewModel::onClearSavedRecipientListSheetFeedback,
        onConfirmSaveRecipientList = viewModel::onConfirmSaveRecipientList,
        onDismissSaveListDialog = viewModel::onDismissSaveListDialog,
    )

    if (showDiscardScheduledEditsDialog && uiState.hasUnsavedScheduledEdits) {
        UnsavedChangesDiscardDialog(
            dialogTestTag = ComposeTestTags.SCHEDULED_EDIT_DISCARD_DIALOG,
            confirmTestTag = ComposeTestTags.SCHEDULED_EDIT_DISCARD_CONFIRM_BUTTON,
            dismissTestTag = ComposeTestTags.SCHEDULED_EDIT_DISCARD_KEEP_BUTTON,
            onConfirmDiscard = {
                showDiscardScheduledEditsDialog = false
                exitCompose()
            },
            onKeepEditing = {
                showDiscardScheduledEditsDialog = false
            },
        )
    }
}

private object ComposeScreenHeader {
    @Composable
    fun TopBar(
        isEditingScheduledSms: Boolean,
        isSubjectFieldVisible: Boolean,
        onBackClick: () -> Unit,
        hasSubjectText: Boolean = false,
        onToggleSubjectField: (() -> Unit)? = null,
        isEditingScheduledMms: Boolean = false,
    ) {
        var menuExpanded by remember { mutableStateOf(false) }
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(
                    onClick = onBackClick,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag(ComposeTestTags.BACK_BUTTON),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.compose_nav_back_cd),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    text =
                        stringResource(
                            if (isEditingScheduledSms) {
                                R.string.compose_title_edit_scheduled
                            } else {
                                R.string.compose_title_new_message
                            },
                        ),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OfflinePrivateBadge()
                if ((!isEditingScheduledSms || isEditingScheduledMms) && onToggleSubjectField != null) {
                    Box {
                        IconButton(
                            onClick = { menuExpanded = true },
                            modifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag(ComposeTestTags.MORE_OPTIONS_BUTTON),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.MoreVert,
                                contentDescription = stringResource(R.string.compose_more_options_cd),
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text =
                                            stringResource(
                                                when {
                                                    isSubjectFieldVisible && hasSubjectText ->
                                                        R.string.compose_menu_remove_subject
                                                    isSubjectFieldVisible -> R.string.compose_menu_hide_subject
                                                    else -> R.string.compose_menu_show_subject
                                                },
                                            ),
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onToggleSubjectField()
                                },
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag(ComposeTestTags.TOGGLE_SUBJECT_MENU_ITEM),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
@Suppress("CyclomaticComplexMethod")
fun ComposeScreen(
    uiState: ComposeUiState,
    onRecipientsChanged: (String) -> Unit,
    onBodyChanged: (String) -> Unit,
    onSendClick: () -> Unit,
    onBackClick: () -> Unit,
    onPickContactClick: () -> Unit = {},
    onOpenSystemContactsClick: () -> Unit = onPickContactClick,
    onAllowContactsClick: () -> Unit = {},
    onOpenContactsSettingsClick: () -> Unit = {},
    onSelectContactSuggestion: (ContactSummary) -> Unit = {},
    onConfirmContactsPermissionRequest: () -> Unit = {},
    onDismissContactsPermissionRationale: () -> Unit = {},
    onUseSystemContactPickerFallback: (() -> Unit)? = null,
    onDismissContactPickerSheet: () -> Unit = {},
    onContactPickerSearchQueryChanged: (String) -> Unit = {},
    onToggleContactPickerSelection: (ContactSummary) -> Unit = {},
    onToggleContactPickerGroupExpanded: (String) -> Unit = {},
    onConfirmMultiSelectContacts: (List<SelectedRecipientChip>) -> Unit = {},
    onSelectMultiNumberContact: (ContactSummary) -> Unit = {},
    onDismissMultiNumberContactDialog: () -> Unit = {},
    onAttachClick: () -> Unit = {},
    onAttachVisualMediaClick: (() -> Unit)? = null,
    onAttachContactClick: (() -> Unit)? = null,
    onInsertContactTextClick: (() -> Unit)? = null,
    onAttachDocumentClick: (() -> Unit)? = null,
    onRecipientQueryChanged: ((String) -> Unit)? = null,
    onCommitRecipientQuery: (() -> Unit)? = null,
    onRemoveRecipientChip: ((String) -> Unit)? = null,
    onRemoveAttachment: (String) -> Unit = {},
    onEditStagedPhoto: (suspend (String, StagedPhotoTransform) -> Boolean)? = null,
    openAttachmentInputStream: ((String) -> InputStream?)? = null,
    onSelectSim: (Int) -> Unit = {},
    onSendSimSelected: (Int) -> Unit = onSelectSim,
    onDismissSendSimPickerSheet: () -> Unit = {},
    onRequestSimPermissionRationale: () -> Unit = {},
    onConfirmSimPermissionRequest: () -> Unit = {},
    onDismissSimPermissionRationale: () -> Unit = {},
    onScheduleClick: () -> Unit = {},
    onDismissScheduleSheet: () -> Unit = {},
    onSelectSchedulePreset: (SchedulePresetOption) -> Unit = {},
    onAdjustCustomSchedule: (Long, Long) -> Unit = { _, _ -> },
    onSetCustomScheduleEpochMillis: ((Long) -> Unit)? = null,
    onSelectScheduleRecurrenceRule: (String?) -> Unit = {},
    onSelectScheduleRecurrenceEndEpochMillis: (Long?) -> Unit = {},
    onSelectScheduleRecurrenceMaxOccurrences: (Int?) -> Unit = {},
    onToggleScheduleAskBeforeSending: (Boolean) -> Unit = {},
    onConfirmScheduleClick: () -> Unit = {},
    onRequestDefaultSmsRoleClick: () -> Unit = {},
    onRetryStatusActionClick: () -> Unit = {},
    onDismissAttachmentValidationError: () -> Unit = {},
    onToggleSignatureEnabled: ((Boolean) -> Unit)? = null,
    onToggleSimpleCharacters: ((Boolean) -> Unit)? = null,
    onSelectMultiRecipientSendMode: ((MultiRecipientSendMode) -> Unit)? = null,
    onInsertQuickReplyTemplate: ((String) -> Unit)? = null,
    onAddQuickReplyTemplate: ((String) -> Unit)? = null,
    onEditQuickReplyTemplate: ((Int, String) -> Unit)? = null,
    onDeleteQuickReplyTemplate: ((Int) -> Unit)? = null,
    onReorderQuickReplyTemplate: ((Int, Int) -> Unit)? = null,
    onResetQuickReplyTemplates: (() -> Unit)? = null,
    onRetryQuickReplyMutation: (() -> Unit)? = null,
    onDismissQuickReplyError: (() -> Unit)? = null,
    onVoiceTypingClick: (() -> Unit)? = null,
    onDismissVoiceTypingHint: () -> Unit = {},
    onToggleSubjectField: (() -> Unit)? = null,
    onSubjectChanged: ((String) -> Unit)? = null,
    onUndoRemoveSubject: ((String) -> Unit)? = null,
    onConsumeSubjectRemovalUndoEvent: (Long) -> Unit = {},
    onForceSmsForLongDraftClick: (() -> Unit)? = null,
    onCancelPendingSmsSend: () -> Unit = {},
    onSendPendingSmsNow: (() -> Unit)? = null,
    onTogglePausePendingSmsSend: (() -> Unit)? = null,
    onExtendPendingSmsSend: (() -> Unit)? = null,
    onOpenRecipientGroupsClick: (() -> Unit)? = null,
    onDismissRecipientGroupsSheet: () -> Unit = {},
    onSelectContactLabelGroup: (ContactLabelGroup) -> Unit = {},
    onSelectSavedRecipientList: (SavedRecipientList) -> Unit = {},
    onOpenSaveListDialog: (() -> Unit)? = null,
    onRenameSavedRecipientList: (SavedRecipientList) -> Unit = {},
    onOverwriteSavedRecipientList: (SavedRecipientList) -> Unit = {},
    onDeleteSavedRecipientList: (SavedRecipientList) -> Unit = {},
    onUndoDeleteSavedRecipientList: (SavedRecipientListDeletionSnapshot) -> Unit = {},
    onConsumeSavedRecipientListSheetFeedback: (Long) -> Unit = {},
    onConfirmSaveRecipientList: (String) -> Unit = {},
    onDismissSaveListDialog: () -> Unit = {},
    onOpenExistingConversation: ((ComposeExistingConversationTarget) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val accessibilityManager = LocalAccessibilityManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val recipientFocusRequester = remember { FocusRequester() }
    val bodyFocusRequester = remember { FocusRequester() }
    val isRecipientLocked = uiState.isEditingScheduledSms || uiState.isSendCountdownActive
    val requestBodyFocus: () -> Unit = {
        if (!uiState.isSendCountdownActive) {
            runCatching { bodyFocusRequester.requestFocus() }.getOrNull()
            if (!isComposeScreenReaderActive(context)) {
                keyboardController?.show()
            }
        }
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val voiceTypingPrompt = stringResource(R.string.compose_voice_typing_prompt)
    val voiceTypingUnavailableHint = stringResource(R.string.compose_voice_typing_unavailable_hint)
    var showQuickReplyStrip by rememberSaveable { mutableStateOf(false) }
    var showQuickReplyManagerSheet by rememberSaveable { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose {
            snackbarHostState.currentSnackbarData?.dismiss()
        }
    }
    LaunchedEffect(uiState.subjectRemovalUndoEvent?.id) {
        val undoEvent = uiState.subjectRemovalUndoEvent ?: return@LaunchedEffect
        snackbarHostState.currentSnackbarData?.dismiss()
        val result =
            showAccessibleActionSnackbar(
                snackbarHostState = snackbarHostState,
                accessibilityManager = accessibilityManager,
                message = resources.getString(R.string.compose_subject_removed_snackbar),
                actionLabel = resources.getString(R.string.compose_subject_undo_cta),
            )
        if (result == SnackbarResult.ActionPerformed) {
            onUndoRemoveSubject?.invoke(undoEvent.removedSubject)
        } else {
            onConsumeSubjectRemovalUndoEvent(undoEvent.id)
        }
    }
    LaunchedEffect(uiState.quickReplyErrorEvent?.id) {
        val errorEvent = uiState.quickReplyErrorEvent ?: return@LaunchedEffect
        snackbarHostState.currentSnackbarData?.dismiss()
        val result =
            showAccessibleActionSnackbar(
                snackbarHostState = snackbarHostState,
                accessibilityManager = accessibilityManager,
                message = resources.getString(quickReplyPersistenceErrorRes(errorEvent.operation)),
                actionLabel =
                    if (onRetryQuickReplyMutation != null) {
                        resources.getString(DesignSystemR.string.quick_reply_manager_retry_cta)
                    } else {
                        null
                    },
            )
        if (result == SnackbarResult.ActionPerformed) {
            onRetryQuickReplyMutation?.invoke()
        }
    }
    val canManageQuickReplies =
        onAddQuickReplyTemplate != null &&
            onEditQuickReplyTemplate != null &&
            onDeleteQuickReplyTemplate != null &&
            onReorderQuickReplyTemplate != null &&
            onResetQuickReplyTemplates != null
    LaunchedEffect(uiState.isSendCountdownActive) {
        if (uiState.isSendCountdownActive) {
            showQuickReplyManagerSheet = false
        }
    }
    var localVoiceTypingHint by remember(uiState.voiceTypingHintMessage) { mutableStateOf<String?>(null) }
    val effectiveVoiceTypingHint = uiState.voiceTypingHintMessage ?: localVoiceTypingHint
    val effectiveRecipientError = uiState.recipientValidationErrorText?.asString() ?: uiState.recipientValidationError
    val effectiveAttachmentError = uiState.attachmentValidationErrorText?.asString() ?: uiState.attachmentValidationError
    val effectiveStatusMessage = uiState.statusText?.asString() ?: uiState.statusMessage
    val effectiveScheduleError = uiState.scheduleValidationErrorText?.asString() ?: uiState.scheduleValidationError
    val effectiveSaveListError = uiState.saveListDialogErrorText?.asString() ?: uiState.saveListDialogError
    val localVoiceTypingLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            VoiceTypingSupport.extractSpokenText(result.resultCode, result.data)?.let { spoken ->
                localVoiceTypingHint = null
                onBodyChanged(VoiceTypingSupport.appendSpokenText(uiState.body, spoken))
            }
        }
    val handleVoiceTypingClick: () -> Unit = {
        if (onVoiceTypingClick != null) {
            onVoiceTypingClick()
        } else {
            VoiceTypingSupport.launchVoiceTyping(
                context = context,
                prompt = voiceTypingPrompt,
                launchIntent = { speechIntent -> localVoiceTypingLauncher.launch(speechIntent) },
                onUnavailable = { localVoiceTypingHint = voiceTypingUnavailableHint },
            )
        }
    }
    val handleInsertTemplate: (String) -> Unit = { template ->
        if (onInsertQuickReplyTemplate != null) {
            onInsertQuickReplyTemplate(template)
        } else {
            onBodyChanged(QuickReplyDefaults.insertTemplate(uiState.body, template))
        }
    }

    ComposeScreenDialogs(
        uiState = uiState,
        onConfirmSimPermissionRequest = onConfirmSimPermissionRequest,
        onDismissSimPermissionRationale = onDismissSimPermissionRationale,
        onConfirmContactsPermissionRequest = onConfirmContactsPermissionRequest,
        onDismissContactsPermissionRationale = onDismissContactsPermissionRationale,
        onSelectMultiNumberContact = onSelectMultiNumberContact,
        onDismissMultiNumberContactDialog = onDismissMultiNumberContactDialog,
        onUseSystemContactPickerFallback = onUseSystemContactPickerFallback,
    )

    if (uiState.showSaveListDialog) {
        ComposeSaveRecipientListDialog(
            initialName = uiState.saveListDialogInitialName,
            isRenameMode = uiState.saveListDialogTargetId != null,
            errorMessage = effectiveSaveListError,
            onConfirm = onConfirmSaveRecipientList,
            onDismiss = onDismissSaveListDialog,
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.surface,
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.testTag(ComposeTestTags.SNACKBAR_HOST),
                )
            },
            topBar = {
                ComposeScreenHeader.TopBar(
                    isEditingScheduledSms = uiState.isEditingScheduledSms,
                    isSubjectFieldVisible = uiState.isSubjectFieldVisible || uiState.subject.isNotBlank(),
                    hasSubjectText = uiState.subject.isNotBlank(),
                    onBackClick = onBackClick,
                    onToggleSubjectField = if (uiState.isSendCountdownActive) null else onToggleSubjectField,
                    isEditingScheduledMms = uiState.isEditingScheduledMms,
                )
            },
            bottomBar = {
                val scheduleSendLabel = stringResource(R.string.compose_schedule_send_cta)
                val showScheduleButton = uiState.canSchedule || uiState.isEditingScheduledSms
                val hasQuickReplyStripContent =
                    uiState.quickReplyTemplates.isNotEmpty() || canManageQuickReplies
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                                .imePadding(),
                    ) {
                        HorizontalDivider(
                            thickness = 1.dp,
                            color = LocalPrivateSmsExtendedColors.current.cardBorder,
                        )
                        Column(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (showQuickReplyStrip && !uiState.isSendCountdownActive && hasQuickReplyStripContent) {
                                QuickReplyTemplateStrip(
                                    templates = uiState.quickReplyTemplates,
                                    onSelectTemplate = handleInsertTemplate,
                                    stripTestTag = ComposeTestTags.QUICK_REPLY_STRIP,
                                    chipTestTag = ComposeTestTags::quickReplyChip,
                                    onManageTemplates =
                                        if (canManageQuickReplies) {
                                            { showQuickReplyManagerSheet = true }
                                        } else {
                                            null
                                        },
                                    manageChipTestTag = ComposeTestTags.QUICK_REPLY_MANAGE_CHIP,
                                    maxTemplatesHeight = 144.dp,
                                )
                            }

                            ComposeControlsAndCounterRow(
                                uiState = uiState,
                                onSelectSim = onSelectSim,
                                onRequestSimPermissionRationale = onRequestSimPermissionRationale,
                                onAttachClick = onAttachClick,
                                onAttachVisualMediaClick = onAttachVisualMediaClick,
                                onAttachContactClick = onAttachContactClick,
                                onInsertContactTextClick = onInsertContactTextClick,
                                onAttachDocumentClick = onAttachDocumentClick,
                                showQuickReplyTemplates = showQuickReplyStrip,
                                onToggleQuickReplyTemplates = { showQuickReplyStrip = !showQuickReplyStrip },
                                canManageQuickReplies = canManageQuickReplies,
                                onToggleSimpleCharacters = onToggleSimpleCharacters,
                            )

                            BoxWithConstraints(
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                val stackActions = showScheduleButton && maxWidth < 200.dp
                                val scheduleIconButton: @Composable () -> Unit = {
                                    OutlinedIconButton(
                                        onClick = onScheduleClick,
                                        enabled = uiState.canSchedule,
                                        modifier =
                                            Modifier
                                                .size(48.dp)
                                                .testTag(ComposeTestTags.SCHEDULE_BUTTON)
                                                .semantics { contentDescription = scheduleSendLabel },
                                        shape = CircleShape,
                                        border = IconButtonDefaults.outlinedIconButtonBorder(enabled = uiState.canSchedule),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Schedule,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                                if (stackActions) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        scheduleIconButton()
                                        ComposeSendActionButton(
                                            uiState = uiState,
                                            onSendClick = onSendClick,
                                            onScheduleLongPress = onScheduleClick,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                } else {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (showScheduleButton) {
                                            scheduleIconButton()
                                        }
                                        ComposeSendActionButton(
                                            uiState = uiState,
                                            onSendClick = onSendClick,
                                            onScheduleLongPress = onScheduleClick,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
        ) { innerPadding ->
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .consumeWindowInsets(innerPadding)
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!uiState.isSmsRoleHeld) {
                    AccessibleStatusBanner(
                        message = stringResource(R.string.compose_role_warning_message),
                        severity = AccessibleStatusBannerSeverity.Warning,
                        modifier = Modifier.testTag(ComposeTestTags.ROLE_WARNING_BANNER),
                        actionsContent = {
                            OutlinedButton(
                                onClick = onRequestDefaultSmsRoleClick,
                                shape = CircleShape,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag(ComposeTestTags.REQUEST_ROLE_BUTTON),
                            ) {
                                Text(stringResource(R.string.compose_set_default_sms_cta))
                            }
                        },
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val displayedQuery =
                        if (uiState.selectedRecipients.isNotEmpty() || onRecipientQueryChanged != null) {
                            uiState.recipientQuery
                        } else {
                            uiState.recipients
                        }
                    ComposeRecipientChipsField(
                        selectedRecipients = uiState.selectedRecipients,
                        queryText = displayedQuery,
                        isEditingScheduledSms = uiState.isEditingScheduledSms,
                        isError = effectiveRecipientError != null,
                        errorMessage = effectiveRecipientError,
                        isLocked = isRecipientLocked,
                        inputFocusRequester = recipientFocusRequester,
                        onQueryChange = { next ->
                            if (onRecipientQueryChanged != null) {
                                onRecipientQueryChanged(next)
                            } else {
                                onRecipientsChanged(next)
                            }
                        },
                        onCommitQuery = {
                            val shouldFocusBody =
                                displayedQuery.isNotBlank() || uiState.selectedRecipients.isNotEmpty()
                            onCommitRecipientQuery?.invoke()
                            if (shouldFocusBody) {
                                requestBodyFocus()
                            }
                        },
                        onRemoveRecipient = { phone -> onRemoveRecipientChip?.invoke(phone) },
                        onPickContactClick = onPickContactClick,
                        onOpenGroupsClick = onOpenRecipientGroupsClick,
                    )
                    LaunchedEffect(Unit) {
                        if (!isRecipientLocked && !uiState.isEditingScheduledSms) {
                            runCatching { recipientFocusRequester.requestFocus() }.getOrNull()
                            if (!isComposeScreenReaderActive(context)) {
                                keyboardController?.show()
                            }
                        }
                    }

                    if (uiState.isEditingScheduledSms) {
                        Text(
                            text =
                                stringResource(
                                    if (uiState.isEditingScheduledMms) {
                                        R.string.compose_scheduled_mms_readonly_note
                                    } else {
                                        R.string.compose_scheduled_recipient_readonly_note
                                    },
                                ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag(ComposeTestTags.SCHEDULED_RECIPIENT_READONLY_NOTE),
                        )
                    }

                    effectiveRecipientError?.let { errorText ->
                        Text(
                            text = errorText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier =
                                Modifier
                                    .testTag(ComposeTestTags.RECIPIENT_ERROR_TEXT)
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }

                    val existingTarget = uiState.existingConversationTarget
                    if (uiState.canShowExistingConversationBanner &&
                        existingTarget != null &&
                        onOpenExistingConversation != null
                    ) {
                        ExistingConversationJumpBanner(
                            target = existingTarget,
                            onOpenConversation = onOpenExistingConversation,
                        )
                    }

                    val displayedSuggestions = uiState.displayedContactSuggestions
                    if (!uiState.isEditingScheduledSms &&
                        !uiState.isSendCountdownActive &&
                        uiState.shouldShowInlineContactsPermissionCard
                    ) {
                        InlineContactsPermissionCard(
                            showOpenSettings = uiState.contactsPermissionDeniedOnce,
                            onAllowContactsClick = onAllowContactsClick,
                            onOpenContactsSettingsClick = onOpenContactsSettingsClick,
                        )
                    } else if (!uiState.isEditingScheduledSms &&
                        !uiState.isSendCountdownActive &&
                        displayedSuggestions.isNotEmpty()
                    ) {
                        ContactSuggestionsCard(
                            suggestions = displayedSuggestions,
                            headerTitle =
                                if (uiState.isShowingRecentContacts) {
                                    stringResource(R.string.compose_recent_contacts_header)
                                } else {
                                    null
                                },
                            onSelectContact = { contact ->
                                onSelectContactSuggestion(contact)
                                requestBodyFocus()
                            },
                            onOpenSystemContacts = onOpenSystemContactsClick,
                        )
                    }
                }

                if (uiState.shouldShowSubjectField) {
                    PrivateSmsLabeledTextField(
                        value = uiState.subject,
                        onValueChange = { raw ->
                            if (!uiState.isSendCountdownActive) {
                                onSubjectChanged?.invoke(sanitizeMmsSubjectInput(raw))
                            }
                        },
                        label = stringResource(R.string.compose_subject_label),
                        placeholder = stringResource(R.string.compose_subject_placeholder),
                        readOnly = uiState.isSendCountdownActive,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag(ComposeTestTags.SUBJECT_INPUT),
                        singleLine = true,
                        shape = MaterialTheme.shapes.medium,
                        supportingText =
                            stringResource(
                                R.string.compose_subject_counter_format,
                                uiState.subject.length,
                                MMS_SUBJECT_MAX_LENGTH,
                            ),
                        supportingTextModifier = Modifier.testTag(ComposeTestTags.SUBJECT_COUNTER),
                        trailingIcon =
                            if (uiState.subject.isNotEmpty() && onSubjectChanged != null && !uiState.isSendCountdownActive) {
                                {
                                    IconButton(
                                        onClick = { onSubjectChanged("") },
                                        modifier =
                                            Modifier
                                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                                .testTag(ComposeTestTags.SUBJECT_CLEAR_BUTTON),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Close,
                                            contentDescription = stringResource(R.string.compose_subject_clear_cd),
                                        )
                                    }
                                }
                            } else {
                                null
                            },
                    )
                }

                val enterToSendActive = uiState.enterKeySendsMessage && !uiState.isEditingScheduledSms
                val canTriggerKeyboardSend = uiState.canSend && !uiState.isEditingScheduledSms
                PrivateSmsLabeledTextField(
                    value = uiState.body,
                    onValueChange = { next ->
                        if (!uiState.isSendCountdownActive) {
                            onBodyChanged(next)
                        }
                    },
                    label = stringResource(R.string.compose_body_label),
                    placeholder = stringResource(R.string.compose_body_placeholder),
                    readOnly = uiState.isSendCountdownActive,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 96.dp)
                            .focusRequester(bodyFocusRequester)
                            .enterToSendKeyEvent(
                                enabled = enterToSendActive,
                                canSend = canTriggerKeyboardSend,
                                onSendClick = onSendClick,
                            ).testTag(ComposeTestTags.BODY_INPUT),
                    keyboardOptions =
                        if (enterToSendActive) {
                            KeyboardOptions(imeAction = ImeAction.Send)
                        } else {
                            KeyboardOptions.Default
                        },
                    keyboardActions =
                        if (enterToSendActive) {
                            KeyboardActions(
                                onSend = {
                                    if (canTriggerKeyboardSend) {
                                        onSendClick()
                                    }
                                },
                            )
                        } else {
                            KeyboardActions.Default
                        },
                    shape = MaterialTheme.shapes.medium,
                    trailingIcon = {
                        IconButton(
                            onClick = handleVoiceTypingClick,
                            enabled = !uiState.isSendCountdownActive,
                            modifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag(ComposeTestTags.VOICE_TYPING_BUTTON),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Mic,
                                contentDescription = stringResource(R.string.compose_voice_typing_cd),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    },
                )

                ComposeSignatureSection(
                    uiState = uiState,
                    onToggleSignatureEnabled =
                        if (uiState.isSendCountdownActive) null else onToggleSignatureEnabled,
                )

                val canPreviewAndEditAttachments = !uiState.isEditingScheduledSms && !uiState.isSendCountdownActive
                if (uiState.scheduledMmsAttachments.isNotEmpty()) {
                    ComposeReadOnlyAttachments.Strip(
                        attachments = uiState.scheduledMmsAttachments,
                    )
                } else {
                    StagedAttachmentPreviewSection(
                        pendingAttachments = uiState.pendingAttachments,
                        canPreviewAndEditAttachments = canPreviewAndEditAttachments,
                        onRemoveAttachment = { uri ->
                            if (canPreviewAndEditAttachments) {
                                onRemoveAttachment(uri)
                            }
                        },
                        onEditStagedPhoto = onEditStagedPhoto,
                        openAttachmentInputStream = openAttachmentInputStream,
                        stripTestTag = ComposeTestTags.ATTACHMENT_STRIP,
                        removeButtonTestTag = { index -> "compose_remove_attachment_$index" },
                        editorTestTagPrefix = "compose_staged_photo_editor",
                    )
                }

                effectiveAttachmentError?.let { attachmentError ->
                    AccessibleStatusBanner(
                        message = attachmentError,
                        severity = AccessibleStatusBannerSeverity.Error,
                        modifier = Modifier.testTag(ComposeTestTags.ATTACHMENT_ERROR_BANNER),
                        actionsContent = {
                            TextButton(
                                onClick = onDismissAttachmentValidationError,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.compose_dismiss_cta))
                            }
                        },
                    )
                }

                effectiveVoiceTypingHint?.let { hintText ->
                    AccessibleStatusBanner(
                        message = hintText,
                        severity = AccessibleStatusBannerSeverity.Info,
                        modifier = Modifier.testTag(ComposeTestTags.VOICE_TYPING_HINT_BANNER),
                        actionsContent = {
                            TextButton(
                                onClick = {
                                    localVoiceTypingHint = null
                                    onDismissVoiceTypingHint()
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.compose_dismiss_cta))
                            }
                        },
                    )
                }

                ComposeMultiRecipientModeRow(
                    uiState = uiState,
                    onSelectMode = onSelectMultiRecipientSendMode,
                    onSaveListClick = onOpenSaveListDialog,
                )

                if (uiState.isLongSmsAutoMms) {
                    ComposeLongSmsAutoMmsRow(
                        decision = uiState.longSmsConversionDecision,
                        onSendAsSmsClick = onForceSmsForLongDraftClick,
                    )
                }

                uiState.pendingSmsSendCountdownSeconds?.takeIf { it > 0 }?.let { remainingSeconds ->
                    ComposeSendDelayCountdownBanner(
                        remainingSeconds = remainingSeconds,
                        onCancelClick = onCancelPendingSmsSend,
                        onSendNowClick = onSendPendingSmsNow,
                        isPaused = uiState.isPendingSmsSendPaused,
                        onTogglePauseClick = onTogglePausePendingSmsSend,
                        onExtendClick = onExtendPendingSmsSend,
                    )
                }

                effectiveStatusMessage?.let { message ->
                    AccessibleStatusBanner(
                        message = message,
                        severity =
                            if (uiState.isStatusError) {
                                AccessibleStatusBannerSeverity.Error
                            } else {
                                AccessibleStatusBannerSeverity.Info
                            },
                        modifier = Modifier.testTag(ComposeTestTags.STATUS_BANNER),
                        actionsContent =
                            when {
                                uiState.isStatusError && uiState.lastFailedAction != null -> {
                                    {
                                        OutlinedButton(
                                            onClick = onRetryStatusActionClick,
                                            shape = CircleShape,
                                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                            modifier =
                                                Modifier
                                                    .heightIn(min = 48.dp)
                                                    .testTag(ComposeTestTags.STATUS_RETRY_BUTTON),
                                        ) {
                                            Text(stringResource(R.string.compose_status_retry_cta))
                                        }
                                    }
                                }
                                uiState.isStatusError && !uiState.isSmsRoleHeld -> {
                                    {
                                        OutlinedButton(
                                            onClick = onRequestDefaultSmsRoleClick,
                                            shape = CircleShape,
                                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                            modifier =
                                                Modifier
                                                    .heightIn(min = 48.dp)
                                                    .testTag(ComposeTestTags.STATUS_REQUEST_ROLE_BUTTON),
                                        ) {
                                            Text(stringResource(R.string.compose_set_default_sms_cta))
                                        }
                                    }
                                }
                                else -> null
                            },
                    )
                }

                if (uiState.hasAnyAttachments) {
                    ComposeScheduleAttachmentsNote()
                } else if (uiState.hasSubject) {
                    ComposeScheduleSubjectNote()
                }

                Text(
                    text = stringResource(R.string.compose_confirm_tap_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (showQuickReplyManagerSheet && canManageQuickReplies && !uiState.isSendCountdownActive) {
            val quickReplyErrorMessage =
                uiState.quickReplyErrorEvent?.let { stringResource(quickReplyPersistenceErrorRes(it.operation)) }
            QuickReplyManagerBottomSheet(
                templates = uiState.quickReplyTemplates,
                onDismissRequest = { showQuickReplyManagerSheet = false },
                onAddTemplate = onAddQuickReplyTemplate!!,
                onEditTemplate = onEditQuickReplyTemplate!!,
                onDeleteTemplate = onDeleteQuickReplyTemplate!!,
                onReorderTemplate = onReorderQuickReplyTemplate!!,
                onResetToDefaults = onResetQuickReplyTemplates!!,
                errorMessage = quickReplyErrorMessage,
                onRetryError = onRetryQuickReplyMutation,
                onDismissError = onDismissQuickReplyError,
            )
        }

        if (uiState.showScheduleSheet) {
            val segmentMetrics =
                remember(uiState.effectiveBodyWithSignature) {
                    SmsSegmentCounter.calculate(uiState.effectiveBodyWithSignature)
                }
            val partLabel =
                pluralStringResource(
                    R.plurals.compose_schedule_sms_parts,
                    segmentMetrics.segmentCount,
                    segmentMetrics.segmentCount,
                )
            val encodingLabel =
                stringResource(
                    if (segmentMetrics.encoding == SmsEncoding.UCS_2) {
                        R.string.compose_encoding_special_chars
                    } else {
                        R.string.compose_encoding_standard
                    },
                )
            val simAndPartSummary =
                if (segmentMetrics.charCount > 0) {
                    stringResource(
                        R.string.compose_schedule_sim_part_remaining_format,
                        uiState.selectedSimChipLabel,
                        partLabel,
                        segmentMetrics.remainingInCurrentSegment,
                        encodingLabel,
                    )
                } else {
                    stringResource(
                        R.string.compose_schedule_sim_part_format,
                        uiState.selectedSimChipLabel,
                        partLabel,
                    )
                }
            ScheduleSendModalBottomSheet(
                selectedPreset = uiState.selectedPreset.toSharedPreset(),
                customScheduledEpochMillis = uiState.customScheduledEpochMillis,
                simAndPartSummary = simAndPartSummary,
                canScheduleExactAlarms = uiState.canScheduleExactAlarms,
                onSelectPreset = { sharedPreset -> onSelectSchedulePreset(sharedPreset.toComposePreset()) },
                onAdjustCustomSchedule = onAdjustCustomSchedule,
                onConfirmClick = onConfirmScheduleClick,
                onCancelClick = onDismissScheduleSheet,
                confirmButtonText =
                    stringResource(
                        if (uiState.isEditingScheduledSms) {
                            R.string.compose_schedule_update_cta
                        } else {
                            R.string.compose_schedule_confirm_cta
                        },
                    ),
                validationError = effectiveScheduleError,
                testTags = ComposeScheduleSendSheetTestTags,
                onSetCustomScheduleEpochMillis = onSetCustomScheduleEpochMillis,
                selectedRecurrenceRule = uiState.selectedRecurrenceRule,
                onSelectRecurrenceRule = onSelectScheduleRecurrenceRule,
                selectedRecurrenceEndEpochMillis = uiState.selectedRecurrenceEndEpochMillis,
                onSelectRecurrenceEndEpochMillis = onSelectScheduleRecurrenceEndEpochMillis,
                selectedRecurrenceMaxOccurrences = uiState.selectedRecurrenceMaxOccurrences,
                onSelectRecurrenceMaxOccurrences = onSelectScheduleRecurrenceMaxOccurrences,
                askBeforeSending = uiState.scheduleAskBeforeSending,
                onAskBeforeSendingChange = onToggleScheduleAskBeforeSending,
            )
        }

        if (uiState.showSendSimPickerSheet && uiState.availableSims.isNotEmpty()) {
            ComposeSendSimPickerSheet(
                availableSims = uiState.availableSims,
                simHighlightColors = uiState.simHighlightColors,
                onSelectSim = onSendSimSelected,
                onDismiss = onDismissSendSimPickerSheet,
            )
        }

        if (uiState.showRecipientGroupsSheet) {
            ComposeRecipientGroupsSheet(
                uiState = uiState,
                onDismiss = onDismissRecipientGroupsSheet,
                onSelectContactLabel = onSelectContactLabelGroup,
                onSelectSavedList = onSelectSavedRecipientList,
                onRenameSavedList = onRenameSavedRecipientList,
                onOverwriteSavedList = onOverwriteSavedRecipientList,
                onDeleteSavedList = onDeleteSavedRecipientList,
                onUndoDeleteSavedList = onUndoDeleteSavedRecipientList,
                onConsumeSheetFeedback = onConsumeSavedRecipientListSheetFeedback,
                onAllowContactsClick = onAllowContactsClick,
                onOpenContactsSettingsClick = onOpenContactsSettingsClick,
            )
        }

        if (uiState.showContactPickerSheet && !uiState.isEditingScheduledSms && !uiState.isSendCountdownActive) {
            ComposeMultiSelectContactPickerSheet(
                contactGroups = uiState.filteredContactPickerGroups,
                searchQuery = uiState.contactPickerSearchQuery,
                onSearchQueryChange = onContactPickerSearchQueryChanged,
                isLoading = uiState.isLoadingAllContacts,
                existingRecipients = uiState.selectedRecipients,
                selectedByKey = uiState.contactPickerDraftSelection,
                expandedGroupIds = uiState.contactPickerExpandedGroupIds,
                onToggleContactSelection = onToggleContactPickerSelection,
                onToggleExpandGroup = onToggleContactPickerGroupExpanded,
                onConfirmSelection = onConfirmMultiSelectContacts,
                onDismiss = onDismissContactPickerSheet,
            )
        }
    }
}

private fun SchedulePresetOption.toSharedPreset(): ScheduleSendPreset =
    when (this) {
        SchedulePresetOption.TONIGHT -> ScheduleSendPreset.LATER_TODAY
        SchedulePresetOption.TOMORROW_MORNING -> ScheduleSendPreset.TOMORROW_MORNING
        SchedulePresetOption.CUSTOM -> ScheduleSendPreset.CUSTOM
    }

private fun ScheduleSendPreset.toComposePreset(): SchedulePresetOption =
    when (this) {
        ScheduleSendPreset.LATER_TODAY -> SchedulePresetOption.TONIGHT
        ScheduleSendPreset.TOMORROW_MORNING -> SchedulePresetOption.TOMORROW_MORNING
        ScheduleSendPreset.CUSTOM -> SchedulePresetOption.CUSTOM
    }

@Composable
private fun InlineContactsPermissionCard(
    showOpenSettings: Boolean,
    onAllowContactsClick: () -> Unit,
    onOpenContactsSettingsClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(ComposeTestTags.CONTACTS_PERMISSION_CARD),
        shape = MaterialTheme.shapes.medium,
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.compose_contacts_card_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
            )
            Text(
                text = stringResource(R.string.compose_contacts_card_body),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
            ) {
                OutlinedButton(
                    onClick = onAllowContactsClick,
                    border = BorderStroke(1.dp, colors.outline),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(ComposeTestTags.CONTACTS_ALLOW_BUTTON),
                ) {
                    Text(stringResource(R.string.compose_contacts_allow_cta))
                }
                if (showOpenSettings) {
                    TextButton(
                        onClick = onOpenContactsSettingsClick,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(ComposeTestTags.CONTACTS_OPEN_SETTINGS_BUTTON),
                    ) {
                        Text(stringResource(R.string.compose_contacts_open_settings_cta))
                    }
                }
            }
        }
    }
}

@Composable
private fun ContactSuggestionsCard(
    suggestions: List<ContactSummary>,
    onSelectContact: (ContactSummary) -> Unit,
    onOpenSystemContacts: () -> Unit,
    headerTitle: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(ComposeTestTags.CONTACT_SUGGESTIONS_CARD),
        shape = MaterialTheme.shapes.medium,
        color = colors.surfaceContainerLowest,
        border = BorderStroke(1.dp, colors.outlineVariant),
        shadowElevation = 2.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (!headerTitle.isNullOrBlank()) {
                Text(
                    text = headerTitle,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurfaceVariant,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                            .semantics { heading() }
                            .testTag(ComposeTestTags.RECENT_CONTACTS_HEADER),
                )
                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.6f))
            }
            suggestions.forEachIndexed { index, contact ->
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .clickable(role = Role.Button) { onSelectContact(contact) }
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                            .testTag(ComposeTestTags.contactSuggestionRow(index)),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    ContactAvatar(
                        initials = contact.avatarInitials,
                        photoUri = contact.photoThumbnailUri,
                        baseSize = 40.dp,
                        maxFontScale = 1.5f,
                        maxDimensionPx = 128,
                        initialsTextStyle = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        contentColor = MaterialTheme.colorScheme.primary,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = contact.displayName,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onSurface,
                        )
                        Text(
                            text = contact.formattedSubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.6f))
            }

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .background(colors.surfaceContainerLow.copy(alpha = 0.5f))
                        .clickable(role = Role.Button, onClick = onOpenSystemContacts)
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .testTag(ComposeTestTags.OPEN_SYSTEM_CONTACTS_BUTTON),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.compose_open_system_contacts),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.primary,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

private fun isComposeScreenReaderActive(context: Context): Boolean {
    val manager = context.getSystemService(AccessibilityManager::class.java)
    return manager?.isEnabled == true && manager.isTouchExplorationEnabled
}
