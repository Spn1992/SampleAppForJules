package com.mysmsapp.privatesms.feature.scheduler

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.designsystem.component.ExactTimingPausedBanner
import com.mysmsapp.privatesms.core.designsystem.component.LockedRebootReadyStrip
import com.mysmsapp.privatesms.core.designsystem.component.MySmsBottomNavBar
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageCardUiModel
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import com.mysmsapp.privatesms.core.designsystem.component.PerSegmentNeedsAttentionCard
import com.mysmsapp.privatesms.core.designsystem.component.PrimaryBottomNavTab
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPreset
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendTimeCalculator
import com.mysmsapp.privatesms.core.designsystem.component.SegmentStatusRowUiModel
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState

/**
 * Typed navigation destination descriptor and Stitch-verified screen entrypoint for `:feature:scheduler`.
 */
object SchedulerDestination {
    const val ROUTE = "messages/scheduler"
    const val ARG_SCHEDULE_UUID = "scheduleUuid"
    const val ROUTE_PATTERN = "$ROUTE?$ARG_SCHEDULE_UUID={$ARG_SCHEDULE_UUID}"

    fun createRoute(selectedScheduleUuid: String? = null): String =
        if (selectedScheduleUuid.isNullOrBlank()) {
            ROUTE
        } else {
            "$ROUTE?$ARG_SCHEDULE_UUID=${Uri.encode(selectedScheduleUuid)}"
        }
}

data class ScheduledQueueItemUiModel(
    val scheduleUuid: String,
    val recipientTitle: String,
    val timingSubtitle: String,
    val simBadgeLabel: String? = null,
    val isEditable: Boolean = true,
)

data class EditableScheduledMessageMeta(
    val scheduleUuid: String,
    val recipientTitle: String,
    val bodyText: String,
    val scheduledForEpochMillis: Long,
    val simLabel: String? = null,
    val partCount: Int = 1,
    val hasSentParts: Boolean = false,
)

data class SchedulerUiState(
    val isLoading: Boolean = false,
    val canScheduleExactAlarms: Boolean = true,
    val isDirectBootReady: Boolean = true,
    val armedDirectBootCount: Int = 0,
    val needsAttentionItems: List<NeedsAttentionMessageCardUiModel> = emptyList(),
    val scheduledItems: List<ScheduledQueueItemUiModel> = emptyList(),
    val sentItems: List<ScheduledQueueItemUiModel> = emptyList(),
    val editableMetaByUuid: Map<String, EditableScheduledMessageMeta> = emptyMap(),
    val editableDetailsByUuid: Map<String, ScheduledMessageActionSheetTarget> = emptyMap(),
    val statusMessage: String? = null,
) {
    companion object {
        /**
         * Canonical Stitch reference state (Node ID `1cb61b2633d94232adf242f3ee809dce`)
         * showing exact-alarm revocation warning, Direct Boot readiness strip, and a 3-part
         * Hindi scheduled SMS where parts 1–2 succeeded and part 3 failed with no service.
         */
        fun previewStitchMockupState(): SchedulerUiState =
            SchedulerUiState(
                isLoading = false,
                canScheduleExactAlarms = false,
                isDirectBootReady = true,
                armedDirectBootCount = 1,
                needsAttentionItems =
                    listOf(
                        NeedsAttentionMessageCardUiModel(
                            scheduleUuid = "11111111-2222-4333-8444-555555555555",
                            recipientTitle = "Maa (+91 98201 44120)",
                            simBadgeLabel = "Airtel SIM 1",
                            scheduleSubtitle = "Today, 6:00 AM · Hindi (3 SMS parts)",
                            segments =
                                listOf(
                                    SegmentStatusRowUiModel(
                                        partNumber = 1,
                                        totalParts = 3,
                                        state = ScheduledMessagePartState.SENT,
                                        statusDetail = "Sent at 6:00 AM",
                                    ),
                                    SegmentStatusRowUiModel(
                                        partNumber = 2,
                                        totalParts = 3,
                                        state = ScheduledMessagePartState.SENT,
                                        statusDetail = "Sent at 6:00 AM",
                                    ),
                                    SegmentStatusRowUiModel(
                                        partNumber = 3,
                                        totalParts = 3,
                                        state = ScheduledMessagePartState.FAILED,
                                        statusDetail = "Failed (No mobile service)",
                                    ),
                                ),
                        ),
                    ),
                scheduledItems =
                    listOf(
                        ScheduledQueueItemUiModel(
                            scheduleUuid = "22222222-3333-4444-8555-666666666666",
                            recipientTitle = "Rohan Sharma",
                            timingSubtitle = "Tomorrow, 8:30 AM · Approximate window (±10 min)",
                        ),
                    ),
                editableDetailsByUuid =
                    mapOf(
                        "11111111-2222-4333-8444-555555555555" to
                            ScheduledMessageActionSheetTarget(
                                scheduleUuid = "11111111-2222-4333-8444-555555555555",
                                recipientTitle = "Maa (+91 98201 44120)",
                                scheduleSubtitle = "Today, 6:00 AM",
                                bodyText = "सुप्रभात माँ, मैं सुरक्षित पहुँच गया हूँ।",
                                scheduledForEpochMillis = 0L,
                                sentPartCount = 2,
                            ),
                        "22222222-3333-4444-8555-666666666666" to
                            ScheduledMessageActionSheetTarget(
                                scheduleUuid = "22222222-3333-4444-8555-666666666666",
                                recipientTitle = "Rohan Sharma",
                                scheduleSubtitle = "Tomorrow, 8:30 AM",
                                bodyText = "See you at the station tomorrow morning.",
                                scheduledForEpochMillis = 0L,
                                sentPartCount = 0,
                            ),
                    ),
            )
    }
}

@Composable
@Suppress("CyclomaticComplexMethod")
fun SchedulerRoute(
    viewModel: SchedulerViewModel,
    onBackClick: () -> Unit,
    onScheduleSmsClick: () -> Unit = {},
    onEditScheduledSmsClick: (String) -> Unit = {},
    onNavigateBottomTab: (PrimaryBottomNavTab) -> Unit = {},
    initialSelectedScheduleUuid: String? = null,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LifecycleResumeEffect(viewModel) {
        viewModel.onForegroundResume()
        onPauseOrDispose { }
    }

    var pendingCancelUuid by remember { mutableStateOf<String?>(null) }
    var needsAttentionSheetUuid by remember { mutableStateOf<String?>(null) }
    var editingUuid by remember { mutableStateOf<String?>(null) }
    var editPreset by remember { mutableStateOf(ScheduleSendPreset.CUSTOM) }
    var editCustomEpochMillis by remember { mutableStateOf<Long?>(null) }
    var editBodyText by remember { mutableStateOf("") }
    var editValidationError by remember { mutableStateOf<String?>(null) }

    fun openInlineEdit(uuid: String) {
        val meta = state.editableMetaByUuid[uuid]
        if (meta == null) {
            onEditScheduledSmsClick(uuid)
            return
        }
        val now = System.currentTimeMillis()
        val initialTime =
            if (ScheduleSendTimeCalculator.isFutureTimestamp(meta.scheduledForEpochMillis, now)) {
                meta.scheduledForEpochMillis
            } else {
                ScheduleSendTimeCalculator.computePresetEpochMillis(ScheduleSendPreset.TOMORROW_MORNING, now)
            }
        editingUuid = uuid
        editPreset = ScheduleSendPreset.CUSTOM
        editCustomEpochMillis = initialTime
        editBodyText = meta.bodyText
        editValidationError = null
    }

    Box(modifier = modifier.fillMaxSize()) {
        SchedulerScreen(
            state = state,
            onBackClick = onBackClick,
            onScheduleSmsClick = onScheduleSmsClick,
            onEditScheduledSmsClick = ::openInlineEdit,
            onSaveScheduledSmsEdit = viewModel::onUpdateScheduledMessage,
            onCancelScheduledSmsClick = { uuid -> pendingCancelUuid = uuid },
            onAllowExactTimingClick = { launchExactAlarmSettings(context, viewModel) },
            onRetryFailedPartsClick = viewModel::onRetryFailedParts,
            onEditOrCancelClick = { uuid -> needsAttentionSheetUuid = uuid },
            onDismissStatusMessage = viewModel::onDismissStatusMessage,
            onSelectBottomTab = onNavigateBottomTab,
            initialSelectedScheduleUuid = initialSelectedScheduleUuid,
            useInternalActionSheetOnCardTap = false,
        )

        val attentionUuid = needsAttentionSheetUuid
        if (attentionUuid != null) {
            val attentionItem = state.needsAttentionItems.firstOrNull { it.scheduleUuid == attentionUuid }
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f))
                        .clickable { needsAttentionSheetUuid = null },
            )
            NeedsAttentionActionSheet(
                recipientTitle = attentionItem?.recipientTitle ?: "Scheduled SMS",
                onEditScheduleClick = {
                    needsAttentionSheetUuid = null
                    openInlineEdit(attentionUuid)
                },
                onCancelMessageClick = {
                    needsAttentionSheetUuid = null
                    pendingCancelUuid = attentionUuid
                },
                onDismiss = { needsAttentionSheetUuid = null },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }

        val activeEditUuid = editingUuid
        val activeEditMeta = activeEditUuid?.let { state.editableMetaByUuid[it] }
        if (activeEditUuid != null && activeEditMeta != null) {
            val simPrefix = activeEditMeta.simLabel?.takeIf { it.isNotBlank() } ?: "Default SIM"
            val partLabel = if (activeEditMeta.partCount == 1) "1 SMS part" else "${activeEditMeta.partCount} SMS parts"
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f))
                        .clickable { editingUuid = null },
            )
            ScheduleSendBottomSheet(
                title = "Edit schedule",
                selectedPreset = editPreset,
                customScheduledEpochMillis = editCustomEpochMillis,
                simAndPartSummary = "$simPrefix · $partLabel",
                canScheduleExactAlarms = state.canScheduleExactAlarms,
                confirmButtonText = "Save changes",
                validationError = editValidationError,
                confirmEnabled = activeEditMeta.hasSentParts || editBodyText.isNotBlank(),
                editableBodyText = if (activeEditMeta.hasSentParts) null else editBodyText,
                onEditableBodyChanged =
                    if (activeEditMeta.hasSentParts) {
                        null
                    } else {
                        { next -> editBodyText = next }
                    },
                bodyLockedNote =
                    if (activeEditMeta.hasSentParts) {
                        "Some SMS parts were already sent. Rescheduling retries only the remaining failed parts."
                    } else {
                        null
                    },
                onSelectPreset = { preset ->
                    val now = System.currentTimeMillis()
                    editPreset = preset
                    val target =
                        ScheduleSendTimeCalculator.computePresetEpochMillis(
                            preset = preset,
                            nowEpochMillis = now,
                            customEpochMillis = editCustomEpochMillis,
                        )
                    editValidationError =
                        if (ScheduleSendTimeCalculator.isFutureTimestamp(target, now)) {
                            null
                        } else {
                            "Choose a future date and time"
                        }
                },
                onAdjustCustomSchedule = { deltaDays, deltaMinutes ->
                    val now = System.currentTimeMillis()
                    val base =
                        editCustomEpochMillis
                            ?: ScheduleSendTimeCalculator.computePresetEpochMillis(ScheduleSendPreset.CUSTOM, now)
                    val adjusted =
                        ScheduleSendTimeCalculator.adjustCustomEpochMillis(
                            baseEpochMillis = base,
                            deltaDays = deltaDays,
                            deltaMinutes = deltaMinutes,
                        )
                    editPreset = ScheduleSendPreset.CUSTOM
                    editCustomEpochMillis = adjusted
                    editValidationError =
                        if (ScheduleSendTimeCalculator.isFutureTimestamp(adjusted, now)) {
                            null
                        } else {
                            "Choose a future date and time"
                        }
                },
                onConfirmClick = {
                    val now = System.currentTimeMillis()
                    val target =
                        ScheduleSendTimeCalculator.computePresetEpochMillis(
                            preset = editPreset,
                            nowEpochMillis = now,
                            customEpochMillis = editCustomEpochMillis,
                        )
                    if (!ScheduleSendTimeCalculator.isFutureTimestamp(target, now)) {
                        editValidationError = "Choose a future date and time"
                        return@ScheduleSendBottomSheet
                    }
                    viewModel.onEditScheduledMessage(
                        scheduleUuid = activeEditUuid,
                        scheduledForEpochMillis = target,
                        bodyText = if (activeEditMeta.hasSentParts) null else editBodyText,
                        nowEpochMillis = now,
                    )
                    editingUuid = null
                },
                onCancelClick = { editingUuid = null },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }

        val cancelTargetUuid = pendingCancelUuid
        if (cancelTargetUuid != null) {
            AlertDialog(
                onDismissRequest = { pendingCancelUuid = null },
                modifier = Modifier.testTag("scheduler_cancel_confirm_dialog"),
                title = { Text("Cancel scheduled SMS?") },
                text = {
                    Text(
                        "This removes the scheduled SMS from the queue and clears its alarm trigger.",
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            pendingCancelUuid = null
                            viewModel.onCancelScheduledMessage(cancelTargetUuid)
                        },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("scheduler_cancel_confirm_button"),
                    ) {
                        Text(
                            text = "Cancel message",
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { pendingCancelUuid = null },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("scheduler_cancel_keep_button"),
                    ) {
                        Text("Keep")
                    }
                },
            )
        }
    }
}

@Composable
private fun NeedsAttentionActionSheet(
    recipientTitle: String,
    onEditScheduleClick: () -> Unit,
    onCancelMessageClick: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("scheduler_needs_attention_action_sheet"),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = colors.surfaceContainerLowest,
        tonalElevation = 4.dp,
        shadowElevation = 10.dp,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(32.dp)
                        .height(4.dp)
                        .background(color = colors.outlineVariant, shape = CircleShape),
            )
            Text(
                text = recipientTitle,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "Choose how to handle this message. Already-sent SMS parts will never be re-sent.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            Button(
                onClick = onEditScheduleClick,
                shape = CircleShape,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("scheduler_attention_edit_button")
                        .semantics { contentDescription = "Edit schedule for $recipientTitle" },
            ) {
                Icon(
                    imageVector = Icons.Outlined.Edit,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Edit schedule",
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            OutlinedButton(
                onClick = onCancelMessageClick,
                shape = CircleShape,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("scheduler_attention_cancel_button")
                        .semantics { contentDescription = "Cancel message for $recipientTitle" },
            ) {
                Icon(
                    imageVector = Icons.Outlined.Delete,
                    contentDescription = null,
                    tint = colors.error,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Cancel message",
                    color = colors.error,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("scheduler_attention_dismiss_button"),
            ) {
                Text("Dismiss")
            }
        }
    }
}

private fun launchExactAlarmSettings(
    context: Context,
    viewModel: SchedulerViewModel,
) {
    runCatching {
        context.startActivity(viewModel.createRequestExactAlarmIntent())
    }
}

@Composable
@Suppress("CyclomaticComplexMethod")
fun SchedulerScreen(
    state: SchedulerUiState,
    onBackClick: () -> Unit = {},
    onScheduleSmsClick: () -> Unit = {},
    onEditScheduledSmsClick: (String) -> Unit = {},
    onSaveScheduledSmsEdit: ((scheduleUuid: String, bodyText: String, scheduledForEpochMillis: Long) -> Unit)? = null,
    onCancelScheduledSmsClick: ((String) -> Unit)? = null,
    onAllowExactTimingClick: () -> Unit = {},
    onRetryFailedPartsClick: (String) -> Unit = {},
    onEditOrCancelClick: ((String) -> Unit)? = null,
    onDismissStatusMessage: () -> Unit = {},
    onSelectBottomTab: (PrimaryBottomNavTab) -> Unit = {},
    initialSelectedScheduleUuid: String? = null,
    showBottomNavBar: Boolean = true,
    useInternalActionSheetOnCardTap: Boolean = true,
    modifier: Modifier = Modifier,
) {
    var activeSheetUuid by remember { mutableStateOf(initialSelectedScheduleUuid?.takeIf { it.isNotBlank() }) }

    LaunchedEffect(initialSelectedScheduleUuid) {
        val candidate = initialSelectedScheduleUuid?.takeIf { it.isNotBlank() }
        if (candidate != null) {
            activeSheetUuid = candidate
        }
    }

    val activeSheetTarget =
        activeSheetUuid?.let { uuid ->
            resolveActionSheetTarget(state, uuid)
        }

    Box(modifier = modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.surface,
            floatingActionButton = {
                ExtendedFloatingActionButton(
                    onClick = onScheduleSmsClick,
                    shape = CircleShape,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("scheduler_new_sms_button")
                            .semantics { contentDescription = "Schedule SMS" },
                    icon = {
                        Icon(
                            imageVector = Icons.Outlined.Schedule,
                            contentDescription = null,
                        )
                    },
                    text = {
                        Text(
                            text = "Schedule SMS",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        )
                    },
                )
            },
            topBar = {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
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
                                    .testTag("scheduler_back_button"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Text(
                            text = "Scheduled Messages",
                            style =
                                MaterialTheme.typography.titleLarge.copy(
                                    fontSize = 18.sp,
                                    lineHeight = 24.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            maxLines = 1,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    OfflinePrivateBadge()
                }
            },
            bottomBar = {
                if (showBottomNavBar) {
                    MySmsBottomNavBar(
                        selectedTab = PrimaryBottomNavTab.MESSAGES,
                        onSelectTab = onSelectBottomTab,
                    )
                }
            },
        ) { innerPadding ->
            LazyColumn(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!state.statusMessage.isNullOrBlank()) {
                    item(key = "scheduler_status_banner") {
                        Surface(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .testTag("scheduler_status_banner")
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = state.statusMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = onDismissStatusMessage,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text("Dismiss", color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
                if (!state.canScheduleExactAlarms) {
                    item(key = "exact_alarm_banner") {
                        ExactTimingPausedBanner(
                            onAllowExactTimingClick = onAllowExactTimingClick,
                        )
                    }
                }

                if (state.isDirectBootReady) {
                    item(key = "direct_boot_strip") {
                        LockedRebootReadyStrip()
                    }
                }

                if (state.needsAttentionItems.isNotEmpty()) {
                    item(key = "needs_attention_header") {
                        Text(
                            text = "Needs attention (${state.needsAttentionItems.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier =
                                Modifier
                                    .padding(horizontal = 2.dp)
                                    .semantics { heading() },
                        )
                    }
                    items(
                        items = state.needsAttentionItems,
                        key = { "needs_attention_${it.scheduleUuid}" },
                    ) { attentionItem ->
                        PerSegmentNeedsAttentionCard(
                            item = attentionItem,
                            onRetryFailedPartsClick = onRetryFailedPartsClick,
                            onEditOrCancelClick = { uuid ->
                                onEditOrCancelClick?.invoke(uuid)
                                if (useInternalActionSheetOnCardTap) {
                                    activeSheetUuid = uuid
                                }
                            },
                        )
                    }
                }

                if (state.scheduledItems.isNotEmpty()) {
                    item(key = "scheduled_header") {
                        Text(
                            text = "Scheduled (${state.scheduledItems.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier =
                                Modifier
                                    .padding(horizontal = 2.dp)
                                    .semantics { heading() },
                        )
                    }
                    items(
                        items = state.scheduledItems,
                        key = { "scheduled_${it.scheduleUuid}" },
                    ) { scheduled ->
                        ScheduledQueueCard(
                            item = scheduled,
                            onClick =
                                if (useInternalActionSheetOnCardTap) {
                                    { activeSheetUuid = scheduled.scheduleUuid }
                                } else {
                                    null
                                },
                            onEditClick =
                                if (scheduled.isEditable) {
                                    { onEditScheduledSmsClick(scheduled.scheduleUuid) }
                                } else {
                                    null
                                },
                            onCancelClick =
                                if (scheduled.isEditable) {
                                    {
                                        (onCancelScheduledSmsClick ?: onEditOrCancelClick)?.invoke(
                                            scheduled.scheduleUuid,
                                        )
                                    }
                                } else {
                                    null
                                },
                        )
                    }
                }

                if (state.sentItems.isNotEmpty()) {
                    item(key = "sent_header") {
                        Text(
                            text = "Sent (${state.sentItems.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier =
                                Modifier
                                    .padding(horizontal = 2.dp)
                                    .semantics { heading() },
                        )
                    }
                    items(
                        items = state.sentItems,
                        key = { "sent_${it.scheduleUuid}" },
                    ) { sent ->
                        ScheduledQueueCard(item = sent)
                    }
                }

                if (!state.isLoading &&
                    state.needsAttentionItems.isEmpty() &&
                    state.scheduledItems.isEmpty() &&
                    state.sentItems.isEmpty()
                ) {
                    item(key = "empty_scheduler_state") {
                        Surface(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .testTag("scheduler_empty_state_card"),
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                            border =
                                BorderStroke(
                                    width = 1.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                                ),
                        ) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "No scheduled messages queued",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text =
                                        "Messages you schedule are tracked per SMS segment so interrupted sends " +
                                            "retry only failed parts without duplicates.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (activeSheetTarget != null) {
            ScheduledMessageActionSheet(
                target = activeSheetTarget,
                onDismiss = { activeSheetUuid = null },
                onConfirmCancel = { uuid ->
                    onCancelScheduledSmsClick?.invoke(uuid)
                },
                onEditInComposer = onEditScheduledSmsClick,
                onSaveEdit = onSaveScheduledSmsEdit,
            )
        }
    }
}

private fun resolveActionSheetTarget(
    state: SchedulerUiState,
    scheduleUuid: String,
): ScheduledMessageActionSheetTarget? {
    state.editableDetailsByUuid[scheduleUuid]?.let { return it }
    state.needsAttentionItems.firstOrNull { it.scheduleUuid == scheduleUuid }?.let { item ->
        return ScheduledMessageActionSheetTarget(
            scheduleUuid = item.scheduleUuid,
            recipientTitle = item.recipientTitle,
            scheduleSubtitle = item.scheduleSubtitle.substringBefore(" · "),
            sentPartCount = item.segments.count { it.state == ScheduledMessagePartState.SENT },
        )
    }
    state.scheduledItems.firstOrNull { it.scheduleUuid == scheduleUuid }?.let { item ->
        return ScheduledMessageActionSheetTarget(
            scheduleUuid = item.scheduleUuid,
            recipientTitle = item.recipientTitle,
            scheduleSubtitle = item.timingSubtitle.substringBefore(" · "),
        )
    }
    return null
}

@Composable
private fun ScheduledQueueCard(
    item: ScheduledQueueItemUiModel,
    onClick: (() -> Unit)? = null,
    onEditClick: (() -> Unit)? = null,
    onCancelClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val manageDescription =
        stringResource(
            R.string.scheduler_queue_card_manage_cd_format,
            item.recipientTitle,
        )
    val cardModifier =
        modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .testTag("scheduled_queue_card_${item.scheduleUuid}")
            .semantics {
                if (onClick != null) {
                    contentDescription = "$manageDescription. ${item.timingSubtitle}"
                }
            }
    val shape = RoundedCornerShape(16.dp)
    val border =
        BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
        )

    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = cardModifier,
            shape = shape,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = border,
        ) {
            ScheduledQueueCardContent(
                item = item,
                isInteractive = true,
                onEditClick = onEditClick,
                onCancelClick = onCancelClick,
            )
        }
    } else {
        Surface(
            modifier = cardModifier,
            shape = shape,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = border,
        ) {
            ScheduledQueueCardContent(
                item = item,
                isInteractive = false,
                onEditClick = onEditClick,
                onCancelClick = onCancelClick,
            )
        }
    }
}

@Composable
private fun ScheduledQueueCardContent(
    item: ScheduledQueueItemUiModel,
    isInteractive: Boolean,
    onEditClick: (() -> Unit)? = null,
    onCancelClick: (() -> Unit)? = null,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = item.recipientTitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = item.timingSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector =
                    if (isInteractive) {
                        Icons.AutoMirrored.Outlined.KeyboardArrowRight
                    } else {
                        Icons.Outlined.Schedule
                    },
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
        }
        if (onEditClick != null || onCancelClick != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onEditClick != null) {
                    OutlinedButton(
                        onClick = onEditClick,
                        shape = CircleShape,
                        modifier =
                            Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("scheduled_edit_${item.scheduleUuid}")
                                .semantics {
                                    contentDescription = "Edit scheduled message for ${item.recipientTitle}"
                                },
                    ) {
                        Text("Edit")
                    }
                }
                if (onCancelClick != null) {
                    TextButton(
                        onClick = onCancelClick,
                        modifier =
                            Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("scheduled_cancel_${item.scheduleUuid}")
                                .semantics {
                                    contentDescription = "Cancel scheduled message for ${item.recipientTitle}"
                                },
                    ) {
                        Text(
                            text = "Cancel",
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}
