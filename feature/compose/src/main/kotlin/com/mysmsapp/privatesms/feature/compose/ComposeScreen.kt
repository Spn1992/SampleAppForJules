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
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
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
    const val CONTACTS_PERMISSION_DIALOG = "compose_contacts_permission_dialog"
    const val CONTACTS_PERMISSION_BUTTON = "compose_contacts_permission_button"
    const val RECIPIENT_CHIPS_ROW = "compose_recipient_chips_row"
    const val CONTACT_SUGGESTIONS_LIST = "compose_contact_suggestions_list"
    const val ADD_TYPED_RECIPIENT_BUTTON = "compose_add_typed_recipient_button"
    const val ATTACH_BUTTON = "compose_attach_button"
    const val ATTACHMENT_STRIP = "compose_attachment_strip"
}

data class RecipientChip(
    val address: String,
    val displayName: String? = null,
) {
    val label: String
        get() = displayName?.takeIf { it.isNotBlank() && it != address }
            ?.let { "$it ($address)" }
            ?: address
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
    val selectedRecipients: List<RecipientChip> = emptyList(),
    val contactSuggestions: List<ContactSuggestion> = emptyList(),
    val hasReadContactsPermission: Boolean = false,
    val showContactsPermissionRationale: Boolean = false,
    val body: String = "",
    val pendingAttachments: List<DraftMmsAttachment> = emptyList(),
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
    val editingScheduleUuid: String? = null,
    val showScheduleSheet: Boolean = false,
    val selectedPreset: SchedulePresetOption = SchedulePresetOption.TOMORROW_MORNING,
    val customScheduledEpochMillis: Long? = null,
) {
    val parsedRecipients: List<String>
        get() {
            val fromChips = selectedRecipients.map { it.address.trim() }.filter { it.isNotEmpty() }
            val fromInput = recipients
                .split(',', ';')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            return (fromChips + fromInput).distinct()
        }

    val isMmsMode: Boolean
        get() = pendingAttachments.isNotEmpty() || parsedRecipients.size > 1

    val canSend: Boolean
        get() = isSmsRoleHeld &&
            !isSending &&
            parsedRecipients.isNotEmpty() &&
            (body.isNotBlank() || pendingAttachments.isNotEmpty())

    val canSchedule: Boolean
        get() = isSmsRoleHeld && !isSending && parsedRecipients.isNotEmpty() && body.isNotBlank()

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
    private val scheduledSmsRadioDispatcher: ScheduledSmsRadioDispatcher? = null,
    private val scheduledMessageLedgerDao: ScheduledMessageLedgerDao? = null,
    private val contactDirectoryProvider: ContactDirectoryProvider = EmptyContactDirectoryProvider,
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
        scheduledSmsRadioDispatcher: ScheduledSmsRadioDispatcher,
        scheduledMessageLedgerDao: ScheduledMessageLedgerDao,
        contactDirectoryProvider: ContactDirectoryProvider,
    ) : this(
        savedStateHandle = savedStateHandle,
        smsRoleController = smsRoleController,
        outboundSmsCustodyHandler = outboundSmsCustodyHandler,
        activeSimProvider = activeSimProvider,
        mmsTransportCoordinator = mmsTransportCoordinator,
        mmsAttachmentUriLoader = mmsAttachmentUriLoader,
        scheduledSmsRadioDispatcher = scheduledSmsRadioDispatcher,
        scheduledMessageLedgerDao = scheduledMessageLedgerDao,
        contactDirectoryProvider = contactDirectoryProvider,
        ioDispatcher = Dispatchers.IO,
    )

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
            hasReadContactsPermission = contactDirectoryProvider.hasReadContactsPermission(),
            body = initialBody,
            isSmsRoleHeld = smsRoleController.isSmsRoleHeld(),
            availableSims = sims,
            selectedSubscriptionId = defaultSubId,
            hasReadPhoneStatePermission = hasPerm,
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
                hasReadContactsPermission = contactDirectoryProvider.hasReadContactsPermission(),
                availableSims = sims,
                selectedSubscriptionId = retainedSubId,
            )
        }
    }

    fun onSelectSim(subscriptionId: Int) {
        _uiState.update { it.copy(selectedSubscriptionId = subscriptionId) }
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
        val query = next.trim()
        if (query.isEmpty() || !contactDirectoryProvider.hasReadContactsPermission()) {
            _uiState.update { it.copy(contactSuggestions = emptyList()) }
            return
        }
        viewModelScope.launch {
            val matches = withContext(ioDispatcher) {
                contactDirectoryProvider.searchContacts(query)
            }
            _uiState.update { current ->
                if (current.recipients.trim() == query) {
                    val existingAddresses = current.selectedRecipients.map { it.address }.toSet()
                    current.copy(
                        contactSuggestions = matches.filterNot { it.phoneNumber in existingAddresses },
                    )
                } else {
                    current
                }
            }
        }
    }

    fun onSelectContactSuggestion(suggestion: ContactSuggestion) {
        val address = suggestion.phoneNumber.trim()
        if (address.isEmpty()) return
        _uiState.update { current ->
            val alreadyPresent = current.selectedRecipients.any { it.address == address }
            val nextChips = if (alreadyPresent) {
                current.selectedRecipients
            } else {
                current.selectedRecipients + RecipientChip(
                    address = address,
                    displayName = suggestion.displayName,
                )
            }
            current.copy(
                recipients = "",
                selectedRecipients = nextChips,
                contactSuggestions = emptyList(),
                statusMessage = null,
            )
        }
    }

    fun onCommitTypedRecipient() {
        val raw = _uiState.value.recipients
        val entries = raw.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
        if (entries.isEmpty()) return
        _uiState.update { current ->
            val existing = current.selectedRecipients.map { it.address }.toSet()
            val added = entries.filterNot { it in existing }.map { RecipientChip(address = it) }
            current.copy(
                recipients = "",
                selectedRecipients = current.selectedRecipients + added,
                contactSuggestions = emptyList(),
                statusMessage = null,
            )
        }
    }

    fun onRemoveRecipientChip(address: String) {
        _uiState.update { current ->
            current.copy(
                selectedRecipients = current.selectedRecipients.filterNot { it.address == address },
                statusMessage = null,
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
        _uiState.update {
            it.copy(
                showContactsPermissionRationale = false,
                hasReadContactsPermission = granted && contactDirectoryProvider.hasReadContactsPermission(),
            )
        }
        val currentQuery = _uiState.value.recipients
        if (granted && currentQuery.isNotBlank()) {
            onRecipientsChanged(currentQuery)
        }
    }

    fun onBodyChanged(next: String) {
        _uiState.update { it.copy(body = next, statusMessage = null) }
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
            _uiState.update { current ->
                if (current.pendingAttachments.any { it.uri == attachment.uri }) {
                    current
                } else {
                    current.copy(
                        pendingAttachments = current.pendingAttachments + attachment,
                        statusMessage = null,
                    )
                }
            }
        }
    }

    fun onRemoveAttachment(uriString: String) {
        _uiState.update { current ->
            current.copy(
                pendingAttachments = current.pendingAttachments.filterNot { it.uri == uriString },
                statusMessage = null,
            )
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
        val recipientList = snapshot.parsedRecipients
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

    val phoneStatePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onSimPermissionResult(granted)
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onContactsPermissionResult(granted)
    }

    val mediaPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            viewModel.onAddAttachment(uri)
        }
    }

    ComposeScreen(
        uiState = uiState,
        onRecipientsChanged = viewModel::onRecipientsChanged,
        onSelectContactSuggestion = viewModel::onSelectContactSuggestion,
        onCommitTypedRecipient = viewModel::onCommitTypedRecipient,
        onRemoveRecipientChip = viewModel::onRemoveRecipientChip,
        onRequestContactsPermissionRationale = viewModel::onRequestContactsPermissionRationale,
        onConfirmContactsPermissionRequest = {
            viewModel.dismissContactsPermissionRationale()
            contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
        },
        onDismissContactsPermissionRationale = viewModel::dismissContactsPermissionRationale,
        onBodyChanged = viewModel::onBodyChanged,
        onAttachClick = {
            mediaPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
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
    onSelectContactSuggestion: (ContactSuggestion) -> Unit = {},
    onCommitTypedRecipient: () -> Unit = {},
    onRemoveRecipientChip: (String) -> Unit = {},
    onRequestContactsPermissionRationale: () -> Unit = {},
    onConfirmContactsPermissionRequest: () -> Unit = {},
    onDismissContactsPermissionRationale: () -> Unit = {},
    onAttachClick: () -> Unit = {},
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

    if (uiState.showContactsPermissionRationale) {
        AlertDialog(
            onDismissRequest = onDismissContactsPermissionRationale,
            modifier = Modifier.testTag(ComposeTestTags.CONTACTS_PERMISSION_DIALOG),
            title = { Text("Search saved contacts") },
            text = {
                Text(
                    "Allow Contacts access so MySMSApp can suggest saved names and numbers offline. " +
                        "You can always type any phone number or short code without granting Contacts access.",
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

                if (uiState.selectedRecipients.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .testTag(ComposeTestTags.RECIPIENT_CHIPS_ROW),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        for (chip in uiState.selectedRecipients) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = CircleShape,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("recipient_chip_${chip.address}"),
                            ) {
                                Row(
                                    modifier = Modifier.padding(start = 12.dp, end = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = chip.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    IconButton(
                                        onClick = { onRemoveRecipientChip(chip.address) },
                                        modifier = Modifier
                                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                            .testTag("remove_recipient_chip_${chip.address}"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Close,
                                            contentDescription = "Remove ${chip.label}",
                                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = uiState.recipients,
                    onValueChange = onRecipientsChanged,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(ComposeTestTags.RECIPIENTS_INPUT),
                    label = { Text("To") },
                    placeholder = {
                        Text(
                            if (uiState.hasReadContactsPermission) {
                                "Contact name, phone number, or short code"
                            } else {
                                "Phone number or short code (e.g. 1909)"
                            },
                        )
                    },
                    trailingIcon = {
                        if (uiState.recipients.isNotBlank()) {
                            IconButton(
                                onClick = onCommitTypedRecipient,
                                modifier = Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag(ComposeTestTags.ADD_TYPED_RECIPIENT_BUTTON),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.PersonAdd,
                                    contentDescription = "Add recipient",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        } else if (!uiState.hasReadContactsPermission) {
                            IconButton(
                                onClick = onRequestContactsPermissionRationale,
                                modifier = Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag(ComposeTestTags.CONTACTS_PERMISSION_BUTTON),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Contacts,
                                    contentDescription = "Search saved contacts",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                )

                if (uiState.contactSuggestions.isNotEmpty()) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(ComposeTestTags.CONTACT_SUGGESTIONS_LIST),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            for (suggestion in uiState.contactSuggestions) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .clickable { onSelectContactSuggestion(suggestion) }
                                        .padding(horizontal = 14.dp, vertical = 10.dp)
                                        .testTag("contact_suggestion_${suggestion.contactId}"),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = suggestion.displayName,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = suggestion.phoneNumber,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.Outlined.PersonAdd,
                                        contentDescription = "Add ${suggestion.displayName}",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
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
                                    .testTag(ComposeTestTags.SIM_CHIP)
                                    .clickable {
                                        when {
                                            !uiState.hasReadPhoneStatePermission -> onRequestSimPermissionRationale()
                                            uiState.availableSims.size > 1 -> simMenuExpanded = true
                                        }
                                    },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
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
                                    )
                                }
                            }
                        }

                        OutlinedButton(
                            onClick = onAttachClick,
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
                    }

                    val statusCounterText = if (uiState.isMmsMode) {
                        val count = uiState.pendingAttachments.size
                        when {
                            count == 1 -> "MMS · 1 attachment"
                            count > 1 -> "MMS · $count attachments"
                            else -> "Group MMS"
                        }
                    } else {
                        val segmentMetrics = remember(uiState.body) {
                            SmsSegmentCounter.calculate(uiState.body)
                        }
                        segmentMetrics.formatSummary()
                    }
                    Text(
                        text = statusCounterText,
                        modifier = Modifier.testTag(ComposeTestTags.SEGMENT_COUNTER),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
            .padding(top = 6.dp, bottom = 2.dp)
            .testTag(ComposeTestTags.ATTACHMENT_STRIP),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        attachments.forEachIndexed { index, attachment ->
            Box(modifier = Modifier.padding(top = 6.dp, end = 6.dp)) {
                if (attachment.isImage) {
                    ComposeLocalThumbnail(
                        uriString = attachment.uri,
                        contentDescription = attachment.displayName,
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                } else {
                    Surface(
                        color = colors.surfaceContainerLow,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, colors.outlineVariant),
                        modifier = Modifier.heightIn(min = 56.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Description,
                                contentDescription = null,
                                tint = colors.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = attachment.displayName,
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 8.dp, y = (-8).dp)
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(colors.inverseSurface)
                        .clickable { onRemoveAttachment(attachment.uri) }
                        .testTag("compose_remove_attachment_$index"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Remove attachment",
                        tint = colors.inverseOnSurface,
                        modifier = Modifier.size(14.dp),
                    )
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
