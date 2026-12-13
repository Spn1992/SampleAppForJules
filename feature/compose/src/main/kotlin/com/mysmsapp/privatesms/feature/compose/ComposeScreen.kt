package com.mysmsapp.privatesms.feature.compose

import android.Manifest
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.telephony.SubscriptionManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.ContactPage
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftBudgetEstimator
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftBudgetState
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import kotlin.math.max
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    const val CONFIRM_SCHEDULE_BUTTON = "compose_confirm_schedule_button"
    const val BACK_BUTTON = "compose_back_button"
    const val STATUS_BANNER = "compose_status_banner"
    const val ROLE_WARNING_BANNER = "compose_role_warning_banner"
    const val SIM_CHIP = "compose_sim_chip"
    const val SEGMENT_COUNTER = "compose_segment_counter"
    const val SIM_PERMISSION_DIALOG = "compose_sim_permission_dialog"
    const val ATTACH_BUTTON = "compose_attach_button"
    const val ATTACHMENT_STRIP = "compose_attachment_strip"
    const val ATTACH_MENU_MEDIA = "compose_attach_menu_media"
    const val ATTACH_MENU_FILES = "compose_attach_menu_files"
    const val PICK_CONTACT_BUTTON = "compose_pick_contact_button"
    const val CONTACT_SUGGESTIONS_CARD = "compose_contact_suggestions_card"
    const val OPEN_SYSTEM_CONTACTS_BUTTON = "compose_open_system_contacts_button"
    const val CONTACTS_PERMISSION_DIALOG = "compose_contacts_permission_dialog"
    const val MULTI_NUMBER_PICKER_DIALOG = "compose_multi_number_picker_dialog"

    fun contactSuggestionRow(index: Int): String = "compose_contact_suggestion_$index"
}

enum class SchedulePresetOption {
    TONIGHT,
    TOMORROW_MORNING,
    CUSTOM,
}

object SchedulePresetCalculator {
    private val displayFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("EEE, MMM d · h:mm a", Locale.US)

    fun computePresetEpochMillis(
        preset: SchedulePresetOption,
        nowEpochMillis: Long = System.currentTimeMillis(),
        customEpochMillis: Long? = null,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long {
        val nowZdt = Instant.ofEpochMilli(nowEpochMillis).atZone(zoneId)
        return when (preset) {
            SchedulePresetOption.TONIGHT -> {
                val tonight = nowZdt.toLocalDate().atTime(LocalTime.of(20, 0)).atZone(zoneId)
                val target = if (tonight.isAfter(nowZdt.plusMinutes(1))) {
                    tonight
                } else {
                    tonight.plusDays(1)
                }
                target.toInstant().toEpochMilli()
            }

            SchedulePresetOption.TOMORROW_MORNING -> {
                nowZdt.toLocalDate()
                    .plusDays(1)
                    .atTime(LocalTime.of(8, 30))
                    .atZone(zoneId)
                    .toInstant()
                    .toEpochMilli()
            }

            SchedulePresetOption.CUSTOM -> {
                val candidate = customEpochMillis
                    ?: nowZdt.toLocalDate()
                        .plusDays(1)
                        .atTime(LocalTime.of(9, 0))
                        .atZone(zoneId)
                        .toInstant()
                        .toEpochMilli()
                candidate.coerceAtLeast(nowEpochMillis + 60_000L)
            }
        }
    }

    fun formatScheduleTime(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String = Instant.ofEpochMilli(epochMillis).atZone(zoneId).format(displayFormatter)
}

data class ComposeUiState(
    val recipients: String = "",
    val body: String = "",
    val pendingAttachments: List<DraftMmsAttachment> = emptyList(),
    val mmsBudget: MmsDraftBudgetState? = null,
    val isSmsRoleHeld: Boolean = true,
    val isSending: Boolean = false,
    val statusMessage: String? = null,
    val sentSuccessfully: Boolean = false,
    val scheduledSuccessfully: Boolean = false,
    val scheduledConfirmationMessage: String? = null,
    val availableSims: List<ActiveSimSlot> = emptyList(),
    val selectedSubscriptionId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
    val hasReadPhoneStatePermission: Boolean = false,
    val showSimPermissionRationale: Boolean = false,
    val hasReadContactsPermission: Boolean = false,
    val showContactsPermissionRationale: Boolean = false,
    val contactSuggestions: List<ContactSummary> = emptyList(),
    val multiNumberContactChoices: List<ContactSummary> = emptyList(),
    val editingScheduleUuid: String? = null,
    val showScheduleSheet: Boolean = false,
    val selectedPreset: SchedulePresetOption = SchedulePresetOption.TOMORROW_MORNING,
    val customScheduledEpochMillis: Long? = null,
) {
    val parsedRecipients: List<String>
        get() = recipients
            .split(',', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    val isMmsMode: Boolean
        get() = pendingAttachments.isNotEmpty() || parsedRecipients.size > 1

    val canSend: Boolean
        get() = isSmsRoleHeld &&
            !isSending &&
            parsedRecipients.isNotEmpty() &&
            (body.isNotBlank() || pendingAttachments.isNotEmpty())

    val canSchedule: Boolean
        get() = isSmsRoleHeld && !isSending && recipients.isNotBlank() && body.isNotBlank()

    val isEditingScheduledSms: Boolean
        get() = !editingScheduleUuid.isNullOrBlank()

    val selectedSim: ActiveSimSlot?
        get() = availableSims.firstOrNull { it.subscriptionId == selectedSubscriptionId }
            ?: availableSims.firstOrNull { it.isDefaultSms }
            ?: availableSims.firstOrNull()

    val selectedSimChipLabel: String
        get() = selectedSim?.chipLabel ?: "Default SIM"
}

/**
 * ViewModel for user-confirmed immediate and scheduled SMS/MMS composition (`SPEC.md` Section 4.1 & 4.8).
 * Never auto-sends external `sms:` / `smsto:` payloads; dispatches via [OutboundSmsCustodyHandler]
 * or [MmsTransportCoordinator] strictly on explicit user tap of [onSendClicked], or schedules via
 * [ScheduledSmsRadioDispatcher] strictly on explicit tap of [onConfirmScheduleClicked].
 */
@HiltViewModel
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
    private val contactsResolver: ContactsResolver = EmptyContactsResolver,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    @Inject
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
        contactsResolver: ContactsResolver,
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
        contactsResolver = contactsResolver,
        ioDispatcher = Dispatchers.IO,
    )

    private var contactSearchJob: Job? = null

    private val initialRecipients = savedStateHandle.get<String>(ComposeDestination.ARG_RECIPIENTS).orEmpty()
    private val initialBody = savedStateHandle.get<String>(ComposeDestination.ARG_BODY).orEmpty()
    private val initialScheduleUuid = savedStateHandle.get<String>(ComposeDestination.ARG_SCHEDULE_UUID)
        ?.takeIf { it.isNotBlank() }
    private val initialOpenScheduleSheet = savedStateHandle.get<Boolean>(ComposeDestination.ARG_OPEN_SCHEDULE_SHEET)
        ?: false

    private val _uiState = MutableStateFlow(buildInitialUiState())
    val uiState: StateFlow<ComposeUiState> = _uiState.asStateFlow()

    init {
        if (initialScheduleUuid != null) {
            loadScheduledMessageForEdit(initialScheduleUuid)
        }
    }

    private fun buildInitialUiState(): ComposeUiState {
        val hasPerm = activeSimProvider.hasReadPhoneStatePermission()
        val sims = if (hasPerm) activeSimProvider.getActiveSims() else emptyList()
        val defaultSubId = sims.firstOrNull { it.isDefaultSms }?.subscriptionId
            ?: sims.firstOrNull()?.subscriptionId
            ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
        val canOpenSheetImmediately = initialOpenScheduleSheet &&
            initialRecipients.isNotBlank() &&
            initialBody.isNotBlank()
        return ComposeUiState(
            recipients = initialRecipients,
            body = initialBody,
            isSmsRoleHeld = smsRoleController.isSmsRoleHeld(),
            availableSims = sims,
            selectedSubscriptionId = defaultSubId,
            hasReadPhoneStatePermission = hasPerm,
            hasReadContactsPermission = contactsResolver.hasReadContactsPermission(),
            editingScheduleUuid = initialScheduleUuid,
            showScheduleSheet = canOpenSheetImmediately,
        )
    }

    private fun loadScheduledMessageForEdit(scheduleUuid: String) {
        val dao = scheduledMessageLedgerDao ?: return
        viewModelScope.launch {
            val loaded = withContext(ioDispatcher) {
                dao.getWithParts(scheduleUuid)
            } ?: return@launch
            _uiState.update { current ->
                current.copy(
                    recipients = loaded.message.recipientAddress,
                    body = loaded.message.bodyText,
                    selectedSubscriptionId = loaded.message.subId ?: current.selectedSubscriptionId,
                    editingScheduleUuid = loaded.message.scheduleUuid,
                    selectedPreset = SchedulePresetOption.CUSTOM,
                    customScheduledEpochMillis = loaded.message.scheduledForEpochMillis,
                    statusMessage = null,
                )
            }
        }
    }

    fun applyDraft(recipients: String, body: String) {
        _uiState.update {
            it.copy(
                recipients = recipients,
                body = body,
                sentSuccessfully = false,
                scheduledSuccessfully = false,
                statusMessage = null,
            )
        }
    }

    fun refreshRoleState() {
        val hasPerm = activeSimProvider.hasReadPhoneStatePermission()
        val sims = if (hasPerm) activeSimProvider.getActiveSims() else emptyList()
        _uiState.update { current ->
            val retainedSubId = if (sims.any { it.subscriptionId == current.selectedSubscriptionId }) {
                current.selectedSubscriptionId
            } else {
                sims.firstOrNull { it.isDefaultSms }?.subscriptionId
                    ?: sims.firstOrNull()?.subscriptionId
                    ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
            }
            current.copy(
                isSmsRoleHeld = smsRoleController.isSmsRoleHeld(),
                hasReadPhoneStatePermission = hasPerm,
                hasReadContactsPermission = contactsResolver.hasReadContactsPermission(),
                availableSims = sims,
                selectedSubscriptionId = retainedSubId,
            )
        }
    }

    fun onSelectSim(subscriptionId: Int) {
        _uiState.update { it.copy(selectedSubscriptionId = subscriptionId) }
        recalculateMmsBudget()
    }

    fun onRequestSimPermissionRationale() {
        _uiState.update { it.copy(showSimPermissionRationale = true) }
    }

    fun dismissSimPermissionRationale() {
        _uiState.update { it.copy(showSimPermissionRationale = false) }
    }

    fun onSimPermissionResult(granted: Boolean) {
        _uiState.update { it.copy(showSimPermissionRationale = false) }
        if (granted) {
            refreshRoleState()
        } else {
            _uiState.update {
                it.copy(
                    hasReadPhoneStatePermission = false,
                    availableSims = emptyList(),
                    selectedSubscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                )
            }
        }
    }

    fun onRecipientsChanged(next: String) {
        _uiState.update { it.copy(recipients = next, statusMessage = null) }
        refreshContactSuggestions(next)
    }

    fun onRequestContactsPermissionRationale() {
        _uiState.update { it.copy(showContactsPermissionRationale = true) }
    }

    fun dismissContactsPermissionRationale() {
        _uiState.update { it.copy(showContactsPermissionRationale = false) }
    }

    fun onContactsPermissionResult(granted: Boolean) {
        _uiState.update {
            it.copy(
                showContactsPermissionRationale = false,
                hasReadContactsPermission = granted,
                contactSuggestions = if (granted) it.contactSuggestions else emptyList(),
            )
        }
        if (granted) {
            refreshContactSuggestions(_uiState.value.recipients)
        }
    }

    fun onSelectContactSuggestion(contact: ContactSummary) {
        contactSearchJob?.cancel()
        _uiState.update { current ->
            current.copy(
                recipients = mergeRecipientNumber(current.recipients, contact.phoneNumber, replaceTrailingToken = true),
                contactSuggestions = emptyList(),
                multiNumberContactChoices = emptyList(),
                statusMessage = null,
            )
        }
    }

    fun onPickedContactUri(contactUri: Uri?) {
        if (contactUri == null) return
        viewModelScope.launch {
            val matches = withContext(ioDispatcher) {
                contactsResolver.resolveContactFromPickedUri(contactUri)
            }
            when {
                matches.isEmpty() -> {
                    _uiState.update {
                        it.copy(statusMessage = "Selected contact has no phone number.")
                    }
                }
                matches.size == 1 -> {
                    val chosen = matches.first()
                    _uiState.update { current ->
                        val replaceTrailing = activeRecipientToken(current.recipients).any { ch -> ch.isLetter() }
                        current.copy(
                            recipients = mergeRecipientNumber(
                                currentRecipients = current.recipients,
                                newNumber = chosen.phoneNumber,
                                replaceTrailingToken = replaceTrailing,
                            ),
                            contactSuggestions = emptyList(),
                            multiNumberContactChoices = emptyList(),
                            statusMessage = null,
                        )
                    }
                }
                else -> {
                    _uiState.update {
                        it.copy(
                            multiNumberContactChoices = matches,
                            contactSuggestions = emptyList(),
                            statusMessage = null,
                        )
                    }
                }
            }
        }
    }

    fun onSelectMultiNumberContact(contact: ContactSummary) {
        _uiState.update { current ->
            val replaceTrailing = activeRecipientToken(current.recipients).any { ch -> ch.isLetter() }
            current.copy(
                recipients = mergeRecipientNumber(
                    currentRecipients = current.recipients,
                    newNumber = contact.phoneNumber,
                    replaceTrailingToken = replaceTrailing,
                ),
                multiNumberContactChoices = emptyList(),
                contactSuggestions = emptyList(),
                statusMessage = null,
            )
        }
    }

    fun dismissMultiNumberContactDialog() {
        _uiState.update { it.copy(multiNumberContactChoices = emptyList()) }
    }

    private fun refreshContactSuggestions(recipientsText: String) {
        contactSearchJob?.cancel()
        val activeToken = activeRecipientToken(recipientsText)
        if (activeToken.isEmpty() || !contactsResolver.hasReadContactsPermission()) {
            _uiState.update { it.copy(contactSuggestions = emptyList()) }
            return
        }
        contactSearchJob = viewModelScope.launch {
            val suggestions = withContext(ioDispatcher) {
                contactsResolver.searchContacts(activeToken, limit = ContactsResolver.DEFAULT_SEARCH_LIMIT)
            }
            _uiState.update { current ->
                if (activeRecipientToken(current.recipients) == activeToken) {
                    current.copy(contactSuggestions = suggestions)
                } else {
                    current
                }
            }
        }
    }

    private fun activeRecipientToken(recipientsText: String): String {
        val lastDelimiter = recipientsText.lastIndexOfAny(charArrayOf(',', ';'))
        val tail = if (lastDelimiter >= 0) {
            recipientsText.substring(lastDelimiter + 1)
        } else {
            recipientsText
        }
        return tail.trim()
    }

    private fun mergeRecipientNumber(
        currentRecipients: String,
        newNumber: String,
        replaceTrailingToken: Boolean,
    ): String {
        val cleanedNew = newNumber.trim()
        if (cleanedNew.isEmpty()) return currentRecipients
        val existingTokens = currentRecipients
            .split(',', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toMutableList()

        if (replaceTrailingToken && existingTokens.isNotEmpty()) {
            existingTokens.removeAt(existingTokens.lastIndex)
        }

        val normalizedNew = normalizeRecipientForDedupe(cleanedNew)
        val alreadyPresent = existingTokens.any { normalizeRecipientForDedupe(it) == normalizedNew }
        if (!alreadyPresent) {
            existingTokens += cleanedNew
        }
        return existingTokens.joinToString(", ")
    }

    private fun normalizeRecipientForDedupe(value: String): String {
        val digits = value.filter { it.isDigit() }
        return if (digits.length >= 7) digits.takeLast(10) else value.trim().lowercase(Locale.ROOT)
    }

    fun onBodyChanged(next: String) {
        _uiState.update { current ->
            current.copy(
                body = next,
                mmsBudget = current.mmsBudget?.withTextBody(next),
                statusMessage = null,
            )
        }
    }

    fun onAddAttachment(uri: Uri) {
        val loader = mmsAttachmentUriLoader
        viewModelScope.launch {
            val attachment = withContext(ioDispatcher) {
                loader?.inspectUri(uri) ?: DraftMmsAttachment(
                    uri = uri.toString(),
                    contentType = "image/jpeg",
                    displayName = uri.lastPathSegment?.substringAfterLast('/').orEmpty().ifBlank { "attachment" },
                )
            }
            var updatedAttachments: List<DraftMmsAttachment>? = null
            _uiState.update { current ->
                if (current.pendingAttachments.any { it.uri == attachment.uri }) {
                    current
                } else {
                    val nextList = current.pendingAttachments + attachment
                    updatedAttachments = nextList
                    current.copy(
                        pendingAttachments = nextList,
                        statusMessage = null,
                    )
                }
            }
            if (updatedAttachments != null) {
                recalculateMmsBudget()
            }
        }
    }

    fun onRemoveAttachment(uriString: String) {
        _uiState.update { current ->
            val remaining = current.pendingAttachments.filterNot { it.uri == uriString }
            current.copy(
                pendingAttachments = remaining,
                mmsBudget = if (remaining.isEmpty()) null else current.mmsBudget,
                statusMessage = null,
            )
        }
        if (_uiState.value.pendingAttachments.isNotEmpty()) {
            recalculateMmsBudget()
        }
    }

    private fun recalculateMmsBudget() {
        val snapshot = _uiState.value
        val attachments = snapshot.pendingAttachments
        if (attachments.isEmpty()) {
            _uiState.update { it.copy(mmsBudget = null) }
            return
        }
        val body = snapshot.body
        val subId = snapshot.selectedSubscriptionId
        viewModelScope.launch {
            val budget = withContext(ioDispatcher) {
                val resolver = mmsCarrierConfigResolver
                val loader = mmsAttachmentUriLoader
                if (resolver != null && loader != null) {
                    MmsDraftBudgetEstimator(
                        attachmentPreparer = mmsAttachmentPreparer,
                        carrierConfigResolver = resolver,
                        attachmentUriLoader = loader,
                    ).estimateBudget(
                        attachments = attachments,
                        textBody = body,
                        subscriptionId = subId,
                    )
                } else {
                    val maxBytes = resolver?.let { r ->
                        val effectiveSubId = if (subId >= 0) subId else SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
                        runCatching { r.resolveForSubscription(effectiveSubId).maxMessageSizeBytes }.getOrNull()
                    } ?: com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig.DEFAULT_MAX_MESSAGE_SIZE_BYTES
                    MmsDraftBudgetState.fromFallbackSizes(
                        attachments = attachments,
                        textBody = body,
                        maxMessageSizeBytes = maxBytes,
                    )
                }
            }
            _uiState.update { current ->
                if (current.pendingAttachments == attachments) {
                    current.copy(mmsBudget = budget.withTextBody(current.body))
                } else {
                    current
                }
            }
        }
    }

    fun onOpenScheduleSheet() {
        val snapshot = _uiState.value
        if (!snapshot.canSchedule) return
        val defaultCustom = snapshot.customScheduledEpochMillis
            ?: SchedulePresetCalculator.computePresetEpochMillis(SchedulePresetOption.CUSTOM)
        _uiState.update {
            it.copy(
                showScheduleSheet = true,
                customScheduledEpochMillis = defaultCustom,
                statusMessage = null,
            )
        }
    }

    fun onDismissScheduleSheet() {
        _uiState.update { it.copy(showScheduleSheet = false) }
    }

    fun onSelectSchedulePreset(preset: SchedulePresetOption) {
        _uiState.update { current ->
            val customMillis = if (preset == SchedulePresetOption.CUSTOM && current.customScheduledEpochMillis == null) {
                SchedulePresetCalculator.computePresetEpochMillis(SchedulePresetOption.CUSTOM)
            } else {
                current.customScheduledEpochMillis
            }
            current.copy(
                selectedPreset = preset,
                customScheduledEpochMillis = customMillis,
            )
        }
    }

    fun onAdjustCustomSchedule(deltaDays: Long = 0L, deltaMinutes: Long = 0L) {
        val now = System.currentTimeMillis()
        _uiState.update { current ->
            val baseMillis = current.customScheduledEpochMillis
                ?: SchedulePresetCalculator.computePresetEpochMillis(SchedulePresetOption.CUSTOM, now)
            val baseZdt = Instant.ofEpochMilli(baseMillis).atZone(ZoneId.systemDefault())
            val adjusted = baseZdt
                .plusDays(deltaDays)
                .plusMinutes(deltaMinutes)
                .toInstant()
                .toEpochMilli()
                .coerceAtLeast(now + 60_000L)
            current.copy(
                selectedPreset = SchedulePresetOption.CUSTOM,
                customScheduledEpochMillis = adjusted,
            )
        }
    }

    fun onConfirmScheduleClicked(nowEpochMillis: Long = System.currentTimeMillis()) {
        val snapshot = _uiState.value
        val roleHeld = smsRoleController.isSmsRoleHeld()
        if (!roleHeld) {
            _uiState.update {
                it.copy(
                    isSmsRoleHeld = false,
                    showScheduleSheet = false,
                    statusMessage = "Set MySMSApp as your default SMS app to schedule messages.",
                )
            }
            return
        }
        val recipientList = snapshot.recipients
            .split(',', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (recipientList.isEmpty() || snapshot.body.isBlank() || snapshot.isSending) {
            return
        }
        val dispatcher = scheduledSmsRadioDispatcher
        if (dispatcher == null) {
            _uiState.update {
                it.copy(
                    showScheduleSheet = false,
                    statusMessage = "Scheduler is unavailable in this configuration.",
                )
            }
            return
        }

        val scheduledEpochMillis = SchedulePresetCalculator.computePresetEpochMillis(
            preset = snapshot.selectedPreset,
            nowEpochMillis = nowEpochMillis,
            customEpochMillis = snapshot.customScheduledEpochMillis,
        )
        val effectiveSubId = snapshot.selectedSubscriptionId
            .takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
        val simLabel = snapshot.selectedSim?.chipLabel

        _uiState.update { it.copy(isSending = true, showScheduleSheet = false, statusMessage = null) }
        viewModelScope.launch {
            val outcome = runCatching {
                withContext(ioDispatcher) {
                    recipientList.forEachIndexed { index, recipient ->
                        val targetUuid = if (index == 0 && !snapshot.editingScheduleUuid.isNullOrBlank()) {
                            snapshot.editingScheduleUuid
                        } else {
                            UUID.randomUUID().toString()
                        }
                        dispatcher.scheduleMessage(
                            scheduleUuid = targetUuid,
                            conversationId = 0L,
                            recipientAddress = recipient,
                            recipientDisplayName = recipient,
                            bodyText = snapshot.body,
                            subId = effectiveSubId,
                            simLabel = simLabel,
                            scheduledForEpochMillis = scheduledEpochMillis,
                            nowEpochMillis = nowEpochMillis,
                        )
                    }
                }
            }
            if (outcome.isSuccess) {
                val formatted = SchedulePresetCalculator.formatScheduleTime(scheduledEpochMillis)
                val confirmation = if (snapshot.isEditingScheduledSms) {
                    "Updated scheduled SMS for $formatted."
                } else {
                    "Scheduled SMS for $formatted."
                }
                _uiState.update {
                    it.copy(
                        isSending = false,
                        scheduledSuccessfully = true,
                        scheduledConfirmationMessage = confirmation,
                        statusMessage = confirmation,
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isSending = false,
                        scheduledSuccessfully = false,
                        statusMessage = "Unable to schedule SMS. Please try again.",
                    )
                }
            }
        }
    }
    fun onSendClicked() {
        val snapshot = _uiState.value
        val roleHeld = smsRoleController.isSmsRoleHeld()
        if (!roleHeld) {
            _uiState.update {
                it.copy(
                    isSmsRoleHeld = false,
                    statusMessage = "Set MySMSApp as your default SMS app to send messages.",
                )
            }
            return
        }
        val recipientList = snapshot.parsedRecipients
        if (recipientList.isEmpty() ||
            (snapshot.body.isBlank() && snapshot.pendingAttachments.isEmpty()) ||
            snapshot.isSending
        ) {
            return
        }

        val shouldUseMms = snapshot.pendingAttachments.isNotEmpty() || recipientList.size > 1
        if (shouldUseMms && mmsTransportCoordinator != null) {
            sendMms(snapshot, recipientList)
            return
        }

        _uiState.update { it.copy(isSending = true, statusMessage = null) }
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                outboundSmsCustodyHandler.sendAndPersistSms(
                    recipients = recipientList,
                    body = snapshot.body,
                    subId = snapshot.selectedSubscriptionId,
                )
            }
            when (result) {
                is OutboundSmsResult.Sent -> {
                    _uiState.update {
                        it.copy(
                            isSending = false,
                            sentSuccessfully = true,
                            statusMessage = "Message queued in outbox for sending.",
                        )
                    }
                }
                is OutboundSmsResult.Failed -> {
                    _uiState.update {
                        it.copy(
                            isSending = false,
                            sentSuccessfully = false,
                            statusMessage = "Message failed to send. Saved in failed messages for retry.",
                        )
                    }
                }
            }
        }
    }

    private fun sendMms(snapshot: ComposeUiState, recipientList: List<String>) {
        val coordinator = mmsTransportCoordinator ?: return
        _uiState.update { it.copy(isSending = true, statusMessage = null) }
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                val inputs = if (snapshot.pendingAttachments.isNotEmpty()) {
                    val loader = mmsAttachmentUriLoader
                    snapshot.pendingAttachments.mapNotNull { att ->
                        runCatching { Uri.parse(att.uri) }.getOrNull()?.let { uri ->
                            loader?.readAttachmentInput(uri)
                        }
                    }
                } else {
                    emptyList()
                }
                if (snapshot.pendingAttachments.isNotEmpty() && inputs.isEmpty()) {
                    return@withContext null
                }
                val effectiveSubId = if (snapshot.selectedSubscriptionId >= 0) {
                    snapshot.selectedSubscriptionId
                } else {
                    SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
                }
                coordinator.sendMultimediaMessage(
                    OutboundMmsRequest(
                        recipients = recipientList,
                        textBody = snapshot.body.takeIf { it.isNotBlank() },
                        attachments = inputs,
                        subscriptionId = effectiveSubId,
                    ),
                )
            }

            when (result) {
                null -> {
                    _uiState.update {
                        it.copy(
                            isSending = false,
                            sentSuccessfully = false,
                            statusMessage = "Could not read selected attachment. Please pick the file again.",
                        )
                    }
                }
                is MmsSubmissionResult.InFlight -> {
                    _uiState.update {
                        it.copy(
                            isSending = false,
                            sentSuccessfully = true,
                            pendingAttachments = emptyList(),
                            mmsBudget = null,
                            statusMessage = "MMS queued in outbox for sending.",
                        )
                    }
                }
                is MmsSubmissionResult.Rejected -> {
                    _uiState.update {
                        it.copy(
                            isSending = false,
                            sentSuccessfully = false,
                            statusMessage = result.error.userMessage,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ComposeRoute(
    viewModel: ComposeViewModel,
    initialRecipients: String = "",
    initialBody: String = "",
    onBackClick: () -> Unit,
    onMessageSent: () -> Unit = onBackClick,
    onMessageScheduled: (String) -> Unit = { onMessageSent() },
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(initialRecipients, initialBody) {
        if ((initialRecipients.isNotEmpty() || initialBody.isNotEmpty()) &&
            uiState.recipients.isEmpty() &&
            uiState.body.isEmpty() &&
            !uiState.isEditingScheduledSms
        ) {
            viewModel.applyDraft(initialRecipients, initialBody)
        }
    }

    LifecycleResumeEffect(Unit) {
        viewModel.refreshRoleState()
        onPauseOrDispose { }
    }

    LaunchedEffect(uiState.sentSuccessfully) {
        if (uiState.sentSuccessfully) {
            onMessageSent()
        }
    }

    LaunchedEffect(uiState.scheduledSuccessfully) {
        if (uiState.scheduledSuccessfully) {
            onMessageScheduled(
                uiState.scheduledConfirmationMessage ?: "Message scheduled.",
            )
        }
    }

    var pendingPickAfterPermission by remember { mutableStateOf(false) }

    val phoneStatePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onSimPermissionResult(granted)
    }

    val pickContactLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickContact(),
    ) { uri ->
        viewModel.onPickedContactUri(uri)
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onContactsPermissionResult(granted)
        if (granted && pendingPickAfterPermission) {
            pendingPickAfterPermission = false
            pickContactLauncher.launch(null)
        } else {
            pendingPickAfterPermission = false
        }
    }

    val visualMediaPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            viewModel.onAddAttachment(uri)
        }
    }

    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            viewModel.onAddAttachment(uri)
        }
    }

    ComposeScreen(
        uiState = uiState,
        onRecipientsChanged = viewModel::onRecipientsChanged,
        onBodyChanged = viewModel::onBodyChanged,
        onPickContactClick = {
            if (uiState.hasReadContactsPermission) {
                pickContactLauncher.launch(null)
            } else {
                viewModel.onRequestContactsPermissionRationale()
            }
        },
        onOpenSystemContactsClick = {
            if (uiState.hasReadContactsPermission) {
                pickContactLauncher.launch(null)
            } else {
                viewModel.onRequestContactsPermissionRationale()
            }
        },
        onSelectContactSuggestion = viewModel::onSelectContactSuggestion,
        onConfirmContactsPermissionRequest = {
            viewModel.dismissContactsPermissionRationale()
            pendingPickAfterPermission = true
            contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
        },
        onDismissContactsPermissionRationale = {
            pendingPickAfterPermission = false
            viewModel.dismissContactsPermissionRationale()
        },
        onSelectMultiNumberContact = viewModel::onSelectMultiNumberContact,
        onDismissMultiNumberContactDialog = viewModel::dismissMultiNumberContactDialog,
        onAttachVisualMediaClick = {
            visualMediaPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
            )
        },
        onAttachDocumentClick = {
            documentPickerLauncher.launch(
                arrayOf("audio/*", "text/x-vcard", "text/vcard", "application/pdf"),
            )
        },
        onRemoveAttachment = viewModel::onRemoveAttachment,
        onSelectSim = viewModel::onSelectSim,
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
        onConfirmScheduleClick = viewModel::onConfirmScheduleClicked,
        onBackClick = onBackClick,
    )
}

@Composable
fun ComposeScreen(
    uiState: ComposeUiState,
    onRecipientsChanged: (String) -> Unit,
    onBodyChanged: (String) -> Unit,
    onSendClick: () -> Unit,
    onBackClick: () -> Unit,
    onPickContactClick: () -> Unit = {},
    onOpenSystemContactsClick: () -> Unit = onPickContactClick,
    onSelectContactSuggestion: (ContactSummary) -> Unit = {},
    onConfirmContactsPermissionRequest: () -> Unit = {},
    onDismissContactsPermissionRationale: () -> Unit = {},
    onSelectMultiNumberContact: (ContactSummary) -> Unit = {},
    onDismissMultiNumberContactDialog: () -> Unit = {},
    onAttachClick: () -> Unit = {},
    onAttachVisualMediaClick: (() -> Unit)? = null,
    onAttachDocumentClick: (() -> Unit)? = null,
    onRemoveAttachment: (String) -> Unit = {},
    onSelectSim: (Int) -> Unit = {},
    onRequestSimPermissionRationale: () -> Unit = {},
    onConfirmSimPermissionRequest: () -> Unit = {},
    onDismissSimPermissionRationale: () -> Unit = {},
    onScheduleClick: () -> Unit = {},
    onDismissScheduleSheet: () -> Unit = {},
    onSelectSchedulePreset: (SchedulePresetOption) -> Unit = {},
    onAdjustCustomSchedule: (Long, Long) -> Unit = { _, _ -> },
    onConfirmScheduleClick: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var simMenuExpanded by remember { mutableStateOf(false) }
    var attachMenuExpanded by remember { mutableStateOf(false) }

    if (uiState.showSimPermissionRationale) {
        AlertDialog(
            onDismissRequest = onDismissSimPermissionRationale,
            modifier = Modifier.testTag(ComposeTestTags.SIM_PERMISSION_DIALOG),
            title = { Text("Choose which SIM sends your SMS") },
            text = {
                Text(
                    "Allow phone state access so MySMSApp can list your active SIM cards. " +
                        "If you decline, messages still send using your default SIM.",
                )
            },
            confirmButton = {
                TextButton(onClick = onConfirmSimPermissionRequest) {
                    Text("Allow")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissSimPermissionRationale) {
                    Text("Use default SIM")
                }
            },
        )
    }
    if (uiState.showContactsPermissionRationale) {
        AlertDialog(
            onDismissRequest = onDismissContactsPermissionRationale,
            modifier = Modifier.testTag(ComposeTestTags.CONTACTS_PERMISSION_DIALOG),
            title = { Text("Access contacts to find recipients") },
            text = {
                Text(
                    "Allow contacts access so MySMSApp can suggest saved contacts as you type and " +
                        "resolve names and photos in your inbox. You can still enter phone numbers manually if you decline.",
                )
            },
            confirmButton = {
                TextButton(onClick = onConfirmContactsPermissionRequest) {
                    Text("Allow")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissContactsPermissionRationale) {
                    Text("Not now")
                }
            },
        )
    }

    if (uiState.multiNumberContactChoices.isNotEmpty()) {
        val contactName = uiState.multiNumberContactChoices.first().displayName
        AlertDialog(
            onDismissRequest = onDismissMultiNumberContactDialog,
            modifier = Modifier.testTag(ComposeTestTags.MULTI_NUMBER_PICKER_DIALOG),
            title = { Text(contactName.ifBlank { "Choose phone number" }) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    uiState.multiNumberContactChoices.forEachIndexed { index, choice ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable { onSelectMultiNumberContact(choice) }
                                .testTag("compose_multi_number_option_$index"),
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = choice.phoneNumber,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                choice.phoneTypeLabel?.takeIf { it.isNotBlank() }?.let { typeLabel ->
                                    Text(
                                        text = typeLabel,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = onDismissMultiNumberContactDialog) {
                    Text("Cancel")
                }
            },
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        IconButton(
                            onClick = onBackClick,
                            modifier = Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag(ComposeTestTags.BACK_BUTTON),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Text(
                            text = if (uiState.isEditingScheduledSms) "Edit scheduled SMS" else "New message",
                            modifier = Modifier.semantics { heading() },
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    OfflinePrivateBadge()
                }
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .imePadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (!uiState.isSmsRoleHeld) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(ComposeTestTags.ROLE_WARNING_BANNER),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                    ) {
                        Text(
                            text = "Default SMS access is required before sending. Review your draft below; nothing is sent automatically.",
                            modifier = Modifier.padding(14.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = uiState.recipients,
                        onValueChange = onRecipientsChanged,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(ComposeTestTags.RECIPIENTS_INPUT),
                        label = { Text("To") },
                        placeholder = { Text("Name or phone number") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        trailingIcon = {
                            IconButton(
                                onClick = onPickContactClick,
                                modifier = Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag(ComposeTestTags.PICK_CONTACT_BUTTON),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.PersonAdd,
                                    contentDescription = "Open Android contact picker",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        },
                    )

                    if (uiState.contactSuggestions.isNotEmpty()) {
                        ContactSuggestionsCard(
                            suggestions = uiState.contactSuggestions,
                            onSelectContact = onSelectContactSuggestion,
                            onOpenSystemContacts = onOpenSystemContactsClick,
                        )
                    }
                }

                OutlinedTextField(
                    value = uiState.body,
                    onValueChange = onBodyChanged,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 112.dp)
                        .testTag(ComposeTestTags.BODY_INPUT),
                    label = { Text("Message") },
                    placeholder = { Text("Write an SMS or MMS message") },
                    shape = RoundedCornerShape(12.dp),
                )

                if (uiState.pendingAttachments.isNotEmpty()) {
                    ComposeAttachmentStrip(
                        attachments = uiState.pendingAttachments,
                        onRemoveAttachment = onRemoveAttachment,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = CircleShape,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(ComposeTestTags.SIM_CHIP)
                                    .clickable {
                                        when {
                                            !uiState.hasReadPhoneStatePermission -> onRequestSimPermissionRationale()
                                            uiState.availableSims.size > 1 -> simMenuExpanded = true
                                        }
                                    },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.SimCard,
                                        contentDescription = "Active SIM",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = uiState.selectedSimChipLabel,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }

                            DropdownMenu(
                                expanded = simMenuExpanded,
                                onDismissRequest = { simMenuExpanded = false },
                            ) {
                                for (sim in uiState.availableSims) {
                                    DropdownMenuItem(
                                        text = { Text(sim.chipLabel) },
                                        onClick = {
                                            simMenuExpanded = false
                                            onSelectSim(sim.subscriptionId)
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    )
                                }
                            }
                        }

                        Box {
                            val hasSplitPickers = onAttachVisualMediaClick != null || onAttachDocumentClick != null
                            OutlinedButton(
                                onClick = {
                                    if (hasSplitPickers) {
                                        attachMenuExpanded = true
                                    } else {
                                        onAttachClick()
                                    }
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(ComposeTestTags.ATTACH_BUTTON),
                                shape = CircleShape,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.AttachFile,
                                    contentDescription = "Attach media",
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.size(4.dp))
                                Text("Attach", style = MaterialTheme.typography.labelMedium)
                            }

                            if (hasSplitPickers) {
                                DropdownMenu(
                                    expanded = attachMenuExpanded,
                                    onDismissRequest = { attachMenuExpanded = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Photos & videos") },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Outlined.PhotoLibrary,
                                                contentDescription = null,
                                            )
                                        },
                                        onClick = {
                                            attachMenuExpanded = false
                                            (onAttachVisualMediaClick ?: onAttachClick).invoke()
                                        },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag(ComposeTestTags.ATTACH_MENU_MEDIA),
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Audio & contact card") },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Outlined.Description,
                                                contentDescription = null,
                                            )
                                        },
                                        onClick = {
                                            attachMenuExpanded = false
                                            (onAttachDocumentClick ?: onAttachClick).invoke()
                                        },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag(ComposeTestTags.ATTACH_MENU_FILES),
                                    )
                                }
                            }
                        }
                    }

                    val effectiveMmsBudget = if (uiState.pendingAttachments.isNotEmpty()) {
                        uiState.mmsBudget ?: remember(uiState.pendingAttachments, uiState.body) {
                            MmsDraftBudgetState.fromFallbackSizes(
                                attachments = uiState.pendingAttachments,
                                textBody = uiState.body,
                            )
                        }
                    } else {
                        null
                    }
                    val statusCounterText = when {
                        effectiveMmsBudget != null -> effectiveMmsBudget.formatBudgetLabel()
                        uiState.isMmsMode -> "Group MMS"
                        else -> {
                            val segmentMetrics = remember(uiState.body) {
                                SmsSegmentCounter.calculate(uiState.body)
                            }
                            segmentMetrics.formatSummary()
                        }
                    }
                    val counterColor = if (effectiveMmsBudget?.isOverBudget == true) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Text(
                        text = statusCounterText,
                        modifier = Modifier.testTag(ComposeTestTags.SEGMENT_COUNTER),
                        style = MaterialTheme.typography.bodySmall,
                        color = counterColor,
                    )
                }

                uiState.statusMessage?.let { message ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(ComposeTestTags.STATUS_BANNER)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Text(
                            text = message,
                            modifier = Modifier.padding(14.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }

                // Split action bar matching approved Stitch design (34e7f6de822e40c5b9563b23fd39ab4a)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onScheduleClick,
                        enabled = uiState.canSchedule,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag(ComposeTestTags.SCHEDULE_BUTTON),
                        shape = CircleShape,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Schedule,
                            contentDescription = null,
                            modifier = Modifier
                                .padding(end = 6.dp)
                                .size(18.dp),
                        )
                        Text("Schedule")
                    }

                    Button(
                        onClick = onSendClick,
                        enabled = uiState.canSend,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag(ComposeTestTags.SEND_BUTTON),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                    ) {
                        Text(if (uiState.isMmsMode) "Send MMS" else "Send SMS")
                    }
                }

                Text(
                    text = "Confirm tap required to send or schedule",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (uiState.showScheduleSheet) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f))
                    .clickable(onClick = onDismissScheduleSheet),
            )
            ScheduleSendBottomSheet(
                selectedPreset = uiState.selectedPreset,
                customScheduledEpochMillis = uiState.customScheduledEpochMillis,
                isEditing = uiState.isEditingScheduledSms,
                onSelectPreset = onSelectSchedulePreset,
                onAdjustCustomSchedule = onAdjustCustomSchedule,
                onConfirmScheduleClick = onConfirmScheduleClick,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

@Composable
private fun ContactSuggestionsCard(
    suggestions: List<ContactSummary>,
    onSelectContact: (ContactSummary) -> Unit,
    onOpenSystemContacts: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ComposeTestTags.CONTACT_SUGGESTIONS_CARD),
        shape = RoundedCornerShape(12.dp),
        color = colors.surfaceContainerLowest,
        border = BorderStroke(1.dp, colors.outlineVariant),
        shadowElevation = 2.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            suggestions.forEachIndexed { index, contact ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clickable { onSelectContact(contact) }
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                        .testTag(ComposeTestTags.contactSuggestionRow(index)),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    ContactSuggestionAvatar(
                        displayName = contact.displayName,
                        initials = contact.avatarInitials,
                        photoUri = contact.photoThumbnailUri,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = contact.displayName,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = contact.formattedSubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.6f))
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .background(colors.surfaceContainerLow.copy(alpha = 0.5f))
                    .clickable(onClick = onOpenSystemContacts)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .testTag(ComposeTestTags.OPEN_SYSTEM_CONTACTS_BUTTON),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Open system Contacts",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.primary,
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

@Composable
private fun ContactSuggestionAvatar(
    displayName: String,
    initials: String,
    photoUri: String?,
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = photoUri) {
        value = if (photoUri.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                decodeSampledComposeThumbnail(context, photoUri, maxDimensionPx = 128)
            }
        }
    }

    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(colors.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        val loaded = bitmap
        if (loaded != null) {
            Image(
                bitmap = loaded,
                contentDescription = displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = initials,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.primary,
            )
        }
    }
}

@Composable
private fun ScheduleSendBottomSheet(
    selectedPreset: SchedulePresetOption,
    customScheduledEpochMillis: Long?,
    isEditing: Boolean,
    onSelectPreset: (SchedulePresetOption) -> Unit,
    onAdjustCustomSchedule: (Long, Long) -> Unit,
    onConfirmScheduleClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag(ComposeTestTags.SCHEDULE_SHEET),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 4.dp,
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .width(36.dp)
                    .height(4.dp)
                    .background(
                        color = MaterialTheme.colorScheme.outlineVariant,
                        shape = CircleShape,
                    ),
            )

            Column(
                modifier = Modifier.padding(horizontal = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Schedule send",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = "Saves to All Messages once sent · Direct Boot ready",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SchedulePresetRow(
                label = "Tonight, 8:00 PM",
                selected = selectedPreset == SchedulePresetOption.TONIGHT,
                showChevron = false,
                onClick = { onSelectPreset(SchedulePresetOption.TONIGHT) },
                testTag = ComposeTestTags.SCHEDULE_PRESET_TONIGHT,
            )

            SchedulePresetRow(
                label = "Tomorrow, 8:30 AM",
                selected = selectedPreset == SchedulePresetOption.TOMORROW_MORNING,
                showChevron = false,
                onClick = { onSelectPreset(SchedulePresetOption.TOMORROW_MORNING) },
                testTag = ComposeTestTags.SCHEDULE_PRESET_TOMORROW,
            )

            val customLabel = if (selectedPreset == SchedulePresetOption.CUSTOM && customScheduledEpochMillis != null) {
                "Pick date & time · ${SchedulePresetCalculator.formatScheduleTime(customScheduledEpochMillis)}"
            } else {
                "Pick date & time"
            }
            SchedulePresetRow(
                label = customLabel,
                selected = selectedPreset == SchedulePresetOption.CUSTOM,
                showChevron = selectedPreset != SchedulePresetOption.CUSTOM,
                onClick = { onSelectPreset(SchedulePresetOption.CUSTOM) },
                testTag = ComposeTestTags.SCHEDULE_PRESET_CUSTOM,
            )

            if (selectedPreset == SchedulePresetOption.CUSTOM) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { onAdjustCustomSchedule(-1L, 0L) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("-1 Day")
                    }
                    OutlinedButton(
                        onClick = { onAdjustCustomSchedule(1L, 0L) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag(ComposeTestTags.CUSTOM_DATE_PLUS_DAY),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("+1 Day")
                    }
                    OutlinedButton(
                        onClick = { onAdjustCustomSchedule(0L, 60L) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag(ComposeTestTags.CUSTOM_TIME_PLUS_HOUR),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("+1 Hr")
                    }
                }
            }

            Spacer(modifier = Modifier.height(2.dp))

            Button(
                onClick = onConfirmScheduleClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(ComposeTestTags.CONFIRM_SCHEDULE_BUTTON),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                Text(if (isEditing) "Update schedule" else "Confirm schedule")
            }
        }
    }
}

@Composable
private fun SchedulePresetRow(
    label: String,
    selected: Boolean,
    showChevron: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    val backgroundColor = if (selected) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLowest
    }
    val border = if (selected) {
        null
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    }
    val iconTint = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .testTag(testTag)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = backgroundColor,
        border = border,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Schedule,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = label,
                    style = if (selected) {
                        MaterialTheme.typography.titleMedium
                    } else {
                        MaterialTheme.typography.bodyLarge
                    },
                    color = if (selected) {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                )
            }
            when {
                selected -> Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = "Selected",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                showChevron -> Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun ComposeAttachmentStrip(
    attachments: List<DraftMmsAttachment>,
    onRemoveAttachment: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(top = 4.dp, bottom = 2.dp)
            .testTag(ComposeTestTags.ATTACHMENT_STRIP),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        attachments.forEachIndexed { index, attachment ->
            if (attachment.isImage) {
                Box(
                    modifier = Modifier.size(56.dp),
                ) {
                    ComposeLocalThumbnail(
                        uriString = attachment.uri,
                        contentDescription = attachment.displayName,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(12.dp)),
                    )
                    IconButton(
                        onClick = { onRemoveAttachment(attachment.uri) },
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 12.dp, y = (-12).dp)
                            .size(48.dp)
                            .testTag("compose_remove_attachment_$index"),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(colors.inverseSurface.copy(alpha = 0.85f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Remove ${attachment.displayName}",
                                tint = colors.inverseOnSurface,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            } else {
                val chipIcon = when {
                    attachment.isVCard -> Icons.Outlined.ContactPage
                    attachment.isAudio -> Icons.Outlined.AudioFile
                    attachment.isVideo -> Icons.Outlined.Videocam
                    else -> Icons.Outlined.Description
                }
                Surface(
                    color = colors.surfaceContainerLow,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.7f)),
                    modifier = Modifier.heightIn(min = 56.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = chipIcon,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = attachment.displayName,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.sizeIn(maxWidth = 140.dp),
                        )
                        IconButton(
                            onClick = { onRemoveAttachment(attachment.uri) },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("compose_remove_attachment_$index"),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Remove ${attachment.displayName}",
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ComposeLocalThumbnail(
    uriString: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = uriString) {
        value = withContext(Dispatchers.IO) {
            decodeSampledComposeThumbnail(context, uriString, maxDimensionPx = 192)
        }
    }

    val loaded = bitmap
    if (loaded != null) {
        Image(
            bitmap = loaded,
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    } else {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = modifier,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.Image,
                    contentDescription = contentDescription,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

private fun decodeSampledComposeThumbnail(
    context: Context,
    uriString: String,
    maxDimensionPx: Int,
): ImageBitmap? {
    val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    val boundsOk = runCatching {
        resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        bounds.outWidth > 0 && bounds.outHeight > 0
    }.getOrDefault(false)
    if (!boundsOk) return null

    var sampleSize = 1
    while (bounds.outWidth / (sampleSize * 2) >= maxDimensionPx &&
        bounds.outHeight / (sampleSize * 2) >= maxDimensionPx
    ) {
        sampleSize *= 2
    }

    val decodeOpts = BitmapFactory.Options().apply {
        inSampleSize = max(1, sampleSize)
    }
    return runCatching {
        resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)?.asImageBitmap()
        }
    }.getOrNull()
}
