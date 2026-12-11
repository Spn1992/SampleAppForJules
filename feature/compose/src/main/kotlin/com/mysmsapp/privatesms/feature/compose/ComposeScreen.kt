package com.mysmsapp.privatesms.feature.compose

import android.Manifest
import android.telephony.SubscriptionManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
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
    const val BACK_BUTTON = "compose_back_button"
    const val STATUS_BANNER = "compose_status_banner"
    const val ROLE_WARNING_BANNER = "compose_role_warning_banner"
    const val SIM_CHIP = "compose_sim_chip"
    const val SEGMENT_COUNTER = "compose_segment_counter"
    const val SIM_PERMISSION_DIALOG = "compose_sim_permission_dialog"
}

data class ComposeUiState(
    val recipients: String = "",
    val body: String = "",
    val isSmsRoleHeld: Boolean = true,
    val isSending: Boolean = false,
    val statusMessage: String? = null,
    val sentSuccessfully: Boolean = false,
    val availableSims: List<ActiveSimSlot> = emptyList(),
    val selectedSubscriptionId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
    val hasReadPhoneStatePermission: Boolean = false,
    val showSimPermissionRationale: Boolean = false,
) {
    val canSend: Boolean
        get() = isSmsRoleHeld && !isSending && recipients.isNotBlank() && body.isNotBlank()

    val selectedSim: ActiveSimSlot?
        get() = availableSims.firstOrNull { it.subscriptionId == selectedSubscriptionId }
            ?: availableSims.firstOrNull { it.isDefaultSms }
            ?: availableSims.firstOrNull()

    val selectedSimChipLabel: String
        get() = selectedSim?.chipLabel ?: "Default SIM"
}

/**
 * ViewModel for user-confirmed SMS composition (`SPEC.md` Section 4.1).
 * Never auto-sends external `sms:` / `smsto:` payloads; dispatches via [OutboundSmsCustodyHandler]
 * strictly on explicit user tap of [onSendClicked].
 */
@HiltViewModel
class ComposeViewModel(
    savedStateHandle: SavedStateHandle,
    private val smsRoleController: SmsRoleController,
    private val outboundSmsCustodyHandler: OutboundSmsCustodyHandler,
    private val activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        smsRoleController: SmsRoleController,
        outboundSmsCustodyHandler: OutboundSmsCustodyHandler,
        activeSimProvider: ActiveSimProvider,
    ) : this(
        savedStateHandle = savedStateHandle,
        smsRoleController = smsRoleController,
        outboundSmsCustodyHandler = outboundSmsCustodyHandler,
        activeSimProvider = activeSimProvider,
        ioDispatcher = Dispatchers.IO,
    )

    private val initialRecipients = savedStateHandle.get<String>(ComposeDestination.ARG_RECIPIENTS).orEmpty()
    private val initialBody = savedStateHandle.get<String>(ComposeDestination.ARG_BODY).orEmpty()

    private val _uiState = MutableStateFlow(buildInitialUiState())
    val uiState: StateFlow<ComposeUiState> = _uiState.asStateFlow()

    private fun buildInitialUiState(): ComposeUiState {
        val hasPerm = activeSimProvider.hasReadPhoneStatePermission()
        val sims = if (hasPerm) activeSimProvider.getActiveSims() else emptyList()
        val defaultSubId = sims.firstOrNull { it.isDefaultSms }?.subscriptionId
            ?: sims.firstOrNull()?.subscriptionId
            ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
        return ComposeUiState(
            recipients = initialRecipients,
            body = initialBody,
            isSmsRoleHeld = smsRoleController.isSmsRoleHeld(),
            availableSims = sims,
            selectedSubscriptionId = defaultSubId,
            hasReadPhoneStatePermission = hasPerm,
        )
    }

    fun applyDraft(recipients: String, body: String) {
        _uiState.update {
            it.copy(
                recipients = recipients,
                body = body,
                sentSuccessfully = false,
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
    }

    fun onBodyChanged(next: String) {
        _uiState.update { it.copy(body = next, statusMessage = null) }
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
        val recipientList = snapshot.recipients
            .split(',', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (recipientList.isEmpty() || snapshot.body.isBlank() || snapshot.isSending) {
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
}

@Composable
fun ComposeRoute(
    viewModel: ComposeViewModel,
    initialRecipients: String = "",
    initialBody: String = "",
    onBackClick: () -> Unit,
    onMessageSent: () -> Unit = onBackClick,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(initialRecipients, initialBody) {
        if ((initialRecipients.isNotEmpty() || initialBody.isNotEmpty()) &&
            uiState.recipients.isEmpty() &&
            uiState.body.isEmpty()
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

    val phoneStatePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onSimPermissionResult(granted)
    }

    ComposeScreen(
        uiState = uiState,
        onRecipientsChanged = viewModel::onRecipientsChanged,
        onBodyChanged = viewModel::onBodyChanged,
        onSelectSim = viewModel::onSelectSim,
        onRequestSimPermissionRationale = viewModel::onRequestSimPermissionRationale,
        onConfirmSimPermissionRequest = {
            viewModel.dismissSimPermissionRationale()
            phoneStatePermissionLauncher.launch(Manifest.permission.READ_PHONE_STATE)
        },
        onDismissSimPermissionRationale = viewModel::dismissSimPermissionRationale,
        onSendClick = viewModel::onSendClicked,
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
    onSelectSim: (Int) -> Unit = {},
    onRequestSimPermissionRationale: () -> Unit = {},
    onConfirmSimPermissionRequest: () -> Unit = {},
    onDismissSimPermissionRationale: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var simMenuExpanded by remember { mutableStateOf(false) }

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
    Scaffold(
        modifier = modifier.fillMaxSize(),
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
                        text = "New message",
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

            OutlinedTextField(
                value = uiState.recipients,
                onValueChange = onRecipientsChanged,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(ComposeTestTags.RECIPIENTS_INPUT),
                label = { Text("To") },
                placeholder = { Text("Phone number or short code (e.g. 1909)") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
            )

            OutlinedTextField(
                value = uiState.body,
                onValueChange = onBodyChanged,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 148.dp)
                    .testTag(ComposeTestTags.BODY_INPUT),
                label = { Text("Message") },
                placeholder = { Text("Write an SMS message") },
                shape = RoundedCornerShape(12.dp),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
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

                val segmentMetrics = remember(uiState.body) {
                    SmsSegmentCounter.calculate(uiState.body)
                }
                Text(
                    text = segmentMetrics.formatSummary(),
                    modifier = Modifier.testTag(ComposeTestTags.SEGMENT_COUNTER),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text(
                text = "Confirm tap required to send",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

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

            Spacer(modifier = Modifier.height(4.dp))

            Button(
                onClick = onSendClick,
                enabled = uiState.canSend,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(ComposeTestTags.SEND_BUTTON),
                shape = RoundedCornerShape(24.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Send,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 8.dp),
                )
                Text("Send SMS")
            }
        }
    }
}
