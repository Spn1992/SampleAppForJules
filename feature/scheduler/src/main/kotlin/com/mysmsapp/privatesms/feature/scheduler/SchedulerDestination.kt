package com.mysmsapp.privatesms.feature.scheduler

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Button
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleActionRowLayout
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.MySmsBottomNavBar
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageCardUiModel
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import com.mysmsapp.privatesms.core.designsystem.component.PrimaryBottomNavTab
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsExtendedFloatingActionButton
import com.mysmsapp.privatesms.core.designsystem.component.RetryDismissErrorBanner
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleNeedsAttentionSectionKeys
import com.mysmsapp.privatesms.core.designsystem.component.SearchFilterBackHandler
import com.mysmsapp.privatesms.core.designsystem.component.SimBadgePill
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.component.scheduleEmptyStateItem
import com.mysmsapp.privatesms.core.designsystem.component.scheduleNeedsAttentionSection
import com.mysmsapp.privatesms.core.designsystem.component.scheduleSectionHeaderItem
import com.mysmsapp.privatesms.core.designsystem.component.scheduleStatusBanners
import com.mysmsapp.privatesms.core.designsystem.component.showAccessibleActionSnackbar
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/**
 * Typed navigation destination descriptor and Stitch-verified screen entrypoint for `:feature:scheduler`.
 */
@Serializable
data class SchedulerDestination(
    val scheduleUuid: String? = null,
)

sealed interface ScheduledTimingDisplay {
    data class Sending(
        val formattedTime: String,
    ) : ScheduledTimingDisplay

    data class AwaitingConfirmation(
        val formattedTime: String,
    ) : ScheduledTimingDisplay

    data class Paused(
        val formattedTime: String,
    ) : ScheduledTimingDisplay

    data class ApproximateWindow(
        val formattedTime: String,
    ) : ScheduledTimingDisplay

    data class ExactTime(
        val formattedTime: String,
    ) : ScheduledTimingDisplay

    data class Sent(
        val formattedTime: String,
        val totalParts: Int,
    ) : ScheduledTimingDisplay

    data class SentMms(
        val formattedTime: String,
    ) : ScheduledTimingDisplay
}

sealed interface SchedulerStatusMessage {
    data object Cancelled : SchedulerStatusMessage

    data object ChooseFutureTime : SchedulerStatusMessage

    data object RetryingFailedParts : SchedulerStatusMessage

    data class UpdatedFor(
        val formattedTime: String,
    ) : SchedulerStatusMessage

    data object SendingNow : SchedulerStatusMessage

    data class SkippedNext(
        val formattedTime: String,
    ) : SchedulerStatusMessage

    data object SkipBlockedByEndRule : SchedulerStatusMessage

    data object Paused : SchedulerStatusMessage

    data class ResumedFor(
        val formattedTime: String,
    ) : SchedulerStatusMessage

    data class DuplicatedFor(
        val formattedTime: String,
    ) : SchedulerStatusMessage

    data class DuplicatedWithoutAttachments(
        val formattedTime: String,
    ) : SchedulerStatusMessage

    data object CancelRestored : SchedulerStatusMessage

    data class SkipRestored(
        val formattedTime: String,
    ) : SchedulerStatusMessage

    data object SkipUndoTimeElapsed : SchedulerStatusMessage

    data class SnoozedFor(
        val formattedTime: String,
    ) : SchedulerStatusMessage
}

data class ScheduledQueueItemUiModel(
    val scheduleUuid: String,
    val recipientTitle: String,
    val timingSubtitle: String,
    val bodyPreview: String = "",
    val simBadgeLabel: String? = null,
    val recurrenceBadgeLabel: String? = null,
    val isEditable: Boolean = true,
    val timingDisplay: ScheduledTimingDisplay? = null,
    val isMms: Boolean = false,
    val mmsSubject: String? = null,
    val attachmentCount: Int = 0,
    val groupRecipientCount: Int = 1,
    val recurrenceProgressLabel: String? = null,
    val isPaused: Boolean = false,
    val isAwaitingConfirmation: Boolean = false,
    val askBeforeSending: Boolean = false,
    val subId: Int? = null,
    val scheduledForEpochMillis: Long = 0L,
    val recurrenceRule: String? = null,
)

enum class SchedulerStatusFilter {
    ALL,
    NEEDS_ATTENTION,
    UPCOMING,
    PAUSED,
    RECURRING,
    SENT,
}

data class SchedulerFilterCounts(
    val all: Int = 0,
    val needsAttention: Int = 0,
    val upcoming: Int = 0,
    val paused: Int = 0,
    val recurring: Int = 0,
    val sent: Int = 0,
) {
    fun countFor(filter: SchedulerStatusFilter): Int =
        when (filter) {
            SchedulerStatusFilter.ALL -> all
            SchedulerStatusFilter.NEEDS_ATTENTION -> needsAttention
            SchedulerStatusFilter.UPCOMING -> upcoming
            SchedulerStatusFilter.PAUSED -> paused
            SchedulerStatusFilter.RECURRING -> recurring
            SchedulerStatusFilter.SENT -> sent
        }
}

object SchedulerTestTags {
    const val SEARCH_INPUT = "scheduler_search_input"
    const val SEARCH_CLEAR_BUTTON = "scheduler_search_clear_button"
    const val FILTER_ROW = "scheduler_filter_row"
    const val FILTERED_EMPTY_STATE = "scheduler_filtered_empty_state"
    const val FILTERED_EMPTY_RESET_BUTTON = "scheduler_filtered_empty_reset_button"
    const val CANCEL_CONFIRM_DIALOG = "scheduler_cancel_confirm_dialog"
    const val CANCEL_CONFIRM_BUTTON = "scheduler_cancel_confirm_button"
    const val CANCEL_DISMISS_BUTTON = "scheduler_cancel_keep_button"
    const val SEND_NOW_CONFIRM_DIALOG = "scheduler_send_now_confirm_dialog"
    const val SEND_NOW_CONFIRM_BUTTON = "scheduler_send_now_confirm_button"
    const val SEND_NOW_DISMISS_BUTTON = "scheduler_send_now_dismiss_button"
    const val SKIP_NEXT_CONFIRM_DIALOG = "scheduler_skip_next_confirm_dialog"
    const val SKIP_NEXT_CONFIRM_BUTTON = "scheduler_skip_next_confirm_button"
    const val SKIP_NEXT_DISMISS_BUTTON = "scheduler_skip_next_dismiss_button"
    const val SNACKBAR_HOST = "scheduler_snackbar_host"

    fun filterChip(filter: SchedulerStatusFilter): String =
        when (filter) {
            SchedulerStatusFilter.ALL -> "scheduler_filter_chip_all"
            SchedulerStatusFilter.NEEDS_ATTENTION -> "scheduler_filter_chip_needs_attention"
            SchedulerStatusFilter.UPCOMING -> "scheduler_filter_chip_upcoming"
            SchedulerStatusFilter.PAUSED -> "scheduler_filter_chip_paused"
            SchedulerStatusFilter.RECURRING -> "scheduler_filter_chip_recurring"
            SchedulerStatusFilter.SENT -> "scheduler_filter_chip_sent"
        }
}

data class SchedulerUiState(
    val isLoading: Boolean = false,
    val canScheduleExactAlarms: Boolean = true,
    val isDirectBootReady: Boolean = true,
    val armedDirectBootCount: Int = 0,
    val needsAttentionItems: List<NeedsAttentionMessageCardUiModel> = emptyList(),
    val scheduledItems: List<ScheduledQueueItemUiModel> = emptyList(),
    val sentItems: List<ScheduledQueueItemUiModel> = emptyList(),
    val editableDetailsByUuid: Map<String, ScheduledMessageActionSheetTarget> = emptyMap(),
    val availableSims: List<ActiveSimSlot> = emptyList(),
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val canRetryError: Boolean = false,
    val statusMessageDisplay: SchedulerStatusMessage? = null,
    @StringRes val errorMessageRes: Int? = null,
    val hasLoadError: Boolean = false,
    val retryingScheduleUuids: Set<String> = emptySet(),
    val searchQuery: String = "",
    val selectedStatusFilter: SchedulerStatusFilter = SchedulerStatusFilter.ALL,
    val filterCounts: SchedulerFilterCounts = SchedulerFilterCounts(),
    val totalQueueCount: Int = 0,
    val isFilteredEmpty: Boolean = false,
) {
    val hasActiveSearchOrFilter: Boolean
        get() = searchQuery.isNotBlank() || selectedStatusFilter != SchedulerStatusFilter.ALL

    val hasAnyQueueItems: Boolean
        get() =
            totalQueueCount > 0 ||
                needsAttentionItems.isNotEmpty() ||
                scheduledItems.isNotEmpty() ||
                sentItems.isNotEmpty()
}

@Composable
@Suppress("CyclomaticComplexMethod")
fun SchedulerRoute(
    viewModel: SchedulerViewModel,
    onBackClick: () -> Unit,
    onScheduleSmsClick: () -> Unit = {},
    @Suppress("UnusedParameter") onEditScheduledSmsClick: (String) -> Unit = {},
    onNavigateBottomTab: (PrimaryBottomNavTab) -> Unit = {},
    initialSelectedScheduleUuid: String? = null,
    showBottomNavBar: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val sheetHostState by viewModel.sheetHostState.collectAsStateWithLifecycle()
    val actionSheetDraftState by viewModel.actionSheetDraftState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = context.resources
    val accessibilityManager = LocalAccessibilityManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val latestViewModel by rememberUpdatedState(viewModel)
    val exactAlarmSettingsError = stringResource(R.string.scheduler_error_exact_alarm_settings)

    LifecycleResumeEffect(viewModel) {
        viewModel.onForegroundResume()
        onPauseOrDispose { }
    }

    LaunchedEffect(initialSelectedScheduleUuid) {
        viewModel.onInitialSelectedScheduleUuid(initialSelectedScheduleUuid)
    }

    LaunchedEffect(viewModel, snackbarHostState) {
        var snackbarJob: Job? = null
        viewModel.uiEvents.collect { event ->
            when (event) {
                SchedulerUiEvent.DismissActiveSnackbar -> {
                    snackbarJob?.cancel()
                    snackbarHostState.currentSnackbarData?.dismiss()
                }
                is SchedulerUiEvent.ShowSnackbar -> {
                    snackbarJob?.cancel()
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarJob =
                        launch {
                            val undoAction = event.undoAction
                            var actionPerformed = false
                            try {
                                val message = formatSchedulerStatusMessage(resources, event.message)
                                val actionLabel =
                                    if (undoAction != null) {
                                        resources.getString(R.string.scheduler_snackbar_undo_action)
                                    } else {
                                        null
                                    }
                                val result =
                                    showAccessibleActionSnackbar(
                                        snackbarHostState = snackbarHostState,
                                        accessibilityManager = accessibilityManager,
                                        message = message,
                                        actionLabel = actionLabel,
                                    )
                                if (result == SnackbarResult.ActionPerformed && undoAction != null) {
                                    actionPerformed = true
                                    latestViewModel.onUndoAction(undoAction)
                                }
                            } finally {
                                if (!actionPerformed && undoAction != null) {
                                    latestViewModel.onSnackbarDismissed(undoAction)
                                }
                            }
                        }
                }
            }
        }
    }

    fun openInlineEdit(uuid: String) {
        if (resolveActionSheetTarget(state, uuid) == null) {
            viewModel.dismissNeedsAttentionSheet()
            viewModel.dismissInlineEdit()
            return
        }
        viewModel.openInlineEdit(uuid)
    }

    val screenEditCallbacks =
        remember(viewModel) {
            createScheduledSmsEditCallbacks(viewModel = viewModel)
        }
    val inlineEditCallbacks =
        remember(viewModel) {
            createScheduledSmsEditCallbacks(
                viewModel = viewModel,
                onAfterSave = viewModel::dismissInlineEdit,
            )
        }

    Box(modifier = modifier.fillMaxSize()) {
        SchedulerScreen(
            state = state,
            searchQuery = searchQuery,
            onBackClick = onBackClick,
            onScheduleSmsClick = onScheduleSmsClick,
            onEditScheduledSmsClick = ::openInlineEdit,
            onSaveScheduledSmsEdit = viewModel::onUpdateScheduledMessage,
            onSaveScheduledSmsEditWithDetails = screenEditCallbacks.onSaveScheduledSmsEditWithDetails,
            onSaveScheduledSmsEditWithRecurrence = screenEditCallbacks.onSaveScheduledSmsEditWithRecurrence,
            onSaveScheduledSmsEditWithRecurrenceEndRules =
                screenEditCallbacks.onSaveScheduledSmsEditWithRecurrenceEndRules,
            onSaveScheduledSmsEditWithConfirmation =
                screenEditCallbacks.onSaveScheduledSmsEditWithConfirmation,
            onSendNowScheduledSmsClick = viewModel::requestSendNowConfirmation,
            onSnoozeScheduledSmsClick = viewModel::onSnoozeScheduledMessage,
            onSkipNextScheduledSmsClick = viewModel::requestSkipNextConfirmation,
            onTogglePauseScheduledSmsClick = viewModel::onTogglePauseScheduledMessage,
            onDuplicateScheduledSmsWithConfirmationClick = {
                sourceUuid,
                bodyText,
                scheduledFor,
                subId,
                updateSubId,
                simLabel,
                recurrenceRule,
                updateRecurrenceRule,
                recurrenceEndEpochMillis,
                recurrenceMaxOccurrences,
                updateRecurrenceEndRules,
                askBeforeSending,
                updateAskBeforeSending,
                ->
                viewModel.onDuplicateScheduledMessage(
                    sourceScheduleUuid = sourceUuid,
                    scheduledForEpochMillis = scheduledFor,
                    bodyText = bodyText,
                    subId = subId,
                    updateSubId = updateSubId,
                    simLabel = simLabel,
                    recurrenceRule = recurrenceRule,
                    updateRecurrenceRule = updateRecurrenceRule,
                    recurrenceEndEpochMillis = recurrenceEndEpochMillis,
                    recurrenceMaxOccurrences = recurrenceMaxOccurrences,
                    updateRecurrenceEndRules = updateRecurrenceEndRules,
                    askBeforeSending = askBeforeSending,
                    updateAskBeforeSending = updateAskBeforeSending,
                )
            },
            onDuplicateScheduledSmsClick = {
                sourceUuid,
                bodyText,
                scheduledFor,
                subId,
                updateSubId,
                simLabel,
                recurrenceRule,
                updateRecurrenceRule,
                recurrenceEndEpochMillis,
                recurrenceMaxOccurrences,
                updateRecurrenceEndRules,
                ->
                viewModel.onDuplicateScheduledMessage(
                    sourceScheduleUuid = sourceUuid,
                    scheduledForEpochMillis = scheduledFor,
                    bodyText = bodyText,
                    subId = subId,
                    updateSubId = updateSubId,
                    simLabel = simLabel,
                    recurrenceRule = recurrenceRule,
                    updateRecurrenceRule = updateRecurrenceRule,
                    recurrenceEndEpochMillis = recurrenceEndEpochMillis,
                    recurrenceMaxOccurrences = recurrenceMaxOccurrences,
                    updateRecurrenceEndRules = updateRecurrenceEndRules,
                )
            },
            onCancelScheduledSmsClick = viewModel::requestCancelConfirmation,
            onAllowExactTimingClick = {
                launchExactAlarmSettings(
                    context = context,
                    viewModel = viewModel,
                    errorMessage = exactAlarmSettingsError,
                )
            },
            onRetryFailedPartsClick = viewModel::onRetryFailedParts,
            onEditOrCancelClick = viewModel::openNeedsAttentionSheet,
            onDismissStatusMessage = viewModel::onDismissStatusMessage,
            onRetryErrorClick = viewModel::onRetryLastError,
            onDismissErrorClick = viewModel::onDismissError,
            onSearchQueryChange = viewModel::onSearchQueryChange,
            onClearSearchQuery = viewModel::onClearSearchQuery,
            onSelectStatusFilter = viewModel::onSelectStatusFilter,
            onResetSearchAndFilters = viewModel::onResetSearchAndFilters,
            onSelectBottomTab = onNavigateBottomTab,
            initialSelectedScheduleUuid = initialSelectedScheduleUuid,
            showBottomNavBar = showBottomNavBar,
            useInternalActionSheetOnCardTap = false,
            confirmCancelInActionSheet = false,
            activeSheetUuid = sheetHostState.activeSheetUuid,
            onActiveSheetUuidChange = { uuid ->
                if (uuid == null) {
                    viewModel.dismissActionSheet()
                } else {
                    viewModel.openActionSheet(uuid)
                }
            },
            actionSheetDraftState = actionSheetDraftState,
            onActionSheetDraftStateChange = viewModel::onUpdateActionSheetDraft,
            snackbarHostState = snackbarHostState,
            showStatusSnackbarFromState = false,
        )

        val attentionUuid = sheetHostState.needsAttentionSheetUuid
        if (attentionUuid != null) {
            val attentionItem = state.needsAttentionItems.firstOrNull { it.scheduleUuid == attentionUuid }
            if (attentionItem == null) {
                if (!state.isLoading) {
                    LaunchedEffect(attentionUuid) {
                        viewModel.dismissNeedsAttentionSheet()
                    }
                }
            } else {
                NeedsAttentionActionSheet(
                    recipientTitle =
                        attentionItem.recipientTitle.ifBlank {
                            stringResource(R.string.scheduler_attention_default_recipient)
                        },
                    onEditScheduleClick = {
                        viewModel.dismissNeedsAttentionSheet()
                        openInlineEdit(attentionUuid)
                    },
                    onCancelMessageClick = {
                        viewModel.requestCancelConfirmation(attentionUuid)
                    },
                    onDismiss = viewModel::dismissNeedsAttentionSheet,
                )
            }
        }

        val activeEditTarget = sheetHostState.editingUuid?.let { resolveActionSheetTarget(state, it) }
        if (activeEditTarget != null) {
            ScheduledMessageActionSheet(
                target = activeEditTarget,
                availableSims = state.availableSims,
                openDirectlyInEditMode = true,
                draftState = actionSheetDraftState,
                onDraftStateChange = viewModel::onUpdateActionSheetDraft,
                onDismiss = viewModel::dismissInlineEdit,
                onConfirmCancel = { uuid ->
                    viewModel.dismissInlineEdit()
                    viewModel.onCancelScheduledMessage(uuid)
                },
                onSaveEditWithDetails = inlineEditCallbacks.onSaveScheduledSmsEditWithDetails,
                onSaveEditWithRecurrence = inlineEditCallbacks.onSaveScheduledSmsEditWithRecurrence,
                onSaveEditWithRecurrenceEndRules = inlineEditCallbacks.onSaveScheduledSmsEditWithRecurrenceEndRules,
                onSaveEditWithConfirmation = inlineEditCallbacks.onSaveScheduledSmsEditWithConfirmation,
            )
        }

        val pendingConfirmation = sheetHostState.pendingConfirmation
        if (pendingConfirmation != null) {
            SchedulerPendingActionConfirmDialog(
                pendingConfirmation = pendingConfirmation,
                onConfirm = {
                    viewModel.dismissActionConfirmation()
                    when (pendingConfirmation.actionType) {
                        SchedulerPendingActionType.CANCEL ->
                            viewModel.onCancelScheduledMessage(pendingConfirmation.scheduleUuid)
                        SchedulerPendingActionType.SEND_NOW ->
                            viewModel.onSendScheduledMessageNow(pendingConfirmation.scheduleUuid)
                        SchedulerPendingActionType.SKIP_NEXT ->
                            viewModel.onSkipNextOccurrence(pendingConfirmation.scheduleUuid)
                    }
                },
                onDismiss = viewModel::dismissActionConfirmation,
            )
        }
    }
}

private class ScheduledSmsEditCallbacks(
    val onSaveScheduledSmsEditWithDetails: (
        scheduleUuid: String,
        bodyText: String?,
        scheduledForEpochMillis: Long,
        subId: Int?,
        updateSubId: Boolean,
        simLabel: String?,
    ) -> Unit,
    val onSaveScheduledSmsEditWithRecurrence: (
        scheduleUuid: String,
        bodyText: String?,
        scheduledForEpochMillis: Long,
        subId: Int?,
        updateSubId: Boolean,
        simLabel: String?,
        recurrenceRule: String?,
        updateRecurrenceRule: Boolean,
    ) -> Unit,
    val onSaveScheduledSmsEditWithRecurrenceEndRules: (
        scheduleUuid: String,
        bodyText: String?,
        scheduledForEpochMillis: Long,
        subId: Int?,
        updateSubId: Boolean,
        simLabel: String?,
        recurrenceRule: String?,
        updateRecurrenceRule: Boolean,
        recurrenceEndEpochMillis: Long?,
        recurrenceMaxOccurrences: Int?,
        updateRecurrenceEndRules: Boolean,
    ) -> Unit,
    val onSaveScheduledSmsEditWithConfirmation: (
        scheduleUuid: String,
        bodyText: String?,
        scheduledForEpochMillis: Long,
        subId: Int?,
        updateSubId: Boolean,
        simLabel: String?,
        recurrenceRule: String?,
        updateRecurrenceRule: Boolean,
        recurrenceEndEpochMillis: Long?,
        recurrenceMaxOccurrences: Int?,
        updateRecurrenceEndRules: Boolean,
        askBeforeSending: Boolean,
        updateAskBeforeSending: Boolean,
    ) -> Unit,
)

@Suppress("LongMethod")
private fun createScheduledSmsEditCallbacks(
    viewModel: SchedulerViewModel,
    onAfterSave: () -> Unit = {},
): ScheduledSmsEditCallbacks =
    ScheduledSmsEditCallbacks(
        onSaveScheduledSmsEditWithDetails = { uuid, bodyText, scheduledFor, subId, updateSubId, simLabel ->
            viewModel.onEditScheduledMessage(
                scheduleUuid = uuid,
                scheduledForEpochMillis = scheduledFor,
                bodyText = bodyText,
                subId = subId,
                updateSubId = updateSubId,
                simLabel = simLabel,
            )
            onAfterSave()
        },
        onSaveScheduledSmsEditWithRecurrence = {
            uuid,
            bodyText,
            scheduledFor,
            subId,
            updateSubId,
            simLabel,
            recurrenceRule,
            updateRecurrenceRule,
            ->
            viewModel.onEditScheduledMessage(
                scheduleUuid = uuid,
                scheduledForEpochMillis = scheduledFor,
                bodyText = bodyText,
                subId = subId,
                updateSubId = updateSubId,
                simLabel = simLabel,
                recurrenceRule = recurrenceRule,
                updateRecurrenceRule = updateRecurrenceRule,
            )
            onAfterSave()
        },
        onSaveScheduledSmsEditWithRecurrenceEndRules = {
            uuid,
            bodyText,
            scheduledFor,
            subId,
            updateSubId,
            simLabel,
            recurrenceRule,
            updateRecurrenceRule,
            recurrenceEndEpochMillis,
            recurrenceMaxOccurrences,
            updateRecurrenceEndRules,
            ->
            viewModel.onEditScheduledMessage(
                scheduleUuid = uuid,
                scheduledForEpochMillis = scheduledFor,
                bodyText = bodyText,
                subId = subId,
                updateSubId = updateSubId,
                simLabel = simLabel,
                recurrenceRule = recurrenceRule,
                updateRecurrenceRule = updateRecurrenceRule,
                recurrenceEndEpochMillis = recurrenceEndEpochMillis,
                recurrenceMaxOccurrences = recurrenceMaxOccurrences,
                updateRecurrenceEndRules = updateRecurrenceEndRules,
            )
            onAfterSave()
        },
        onSaveScheduledSmsEditWithConfirmation = {
            uuid,
            bodyText,
            scheduledFor,
            subId,
            updateSubId,
            simLabel,
            recurrenceRule,
            updateRecurrenceRule,
            recurrenceEndEpochMillis,
            recurrenceMaxOccurrences,
            updateRecurrenceEndRules,
            askBeforeSending,
            updateAskBeforeSending,
            ->
            viewModel.onEditScheduledMessage(
                scheduleUuid = uuid,
                scheduledForEpochMillis = scheduledFor,
                bodyText = bodyText,
                subId = subId,
                updateSubId = updateSubId,
                simLabel = simLabel,
                recurrenceRule = recurrenceRule,
                updateRecurrenceRule = updateRecurrenceRule,
                recurrenceEndEpochMillis = recurrenceEndEpochMillis,
                recurrenceMaxOccurrences = recurrenceMaxOccurrences,
                updateRecurrenceEndRules = updateRecurrenceEndRules,
                askBeforeSending = askBeforeSending,
                updateAskBeforeSending = updateAskBeforeSending,
            )
            onAfterSave()
        },
    )

@Composable
private fun NeedsAttentionActionSheet(
    recipientTitle: String,
    onEditScheduleClick: () -> Unit,
    onCancelMessageClick: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceContainerLowest,
        testTag = "scheduler_needs_attention_action_sheet",
        modifier = modifier,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = recipientTitle,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            val editScheduleCd = stringResource(R.string.scheduler_attention_edit_cd_format, recipientTitle)
            val cancelMessageCd = stringResource(R.string.scheduler_attention_cancel_cd_format, recipientTitle)
            Text(
                text = stringResource(R.string.scheduler_attention_sheet_body),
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
                        .semantics { contentDescription = editScheduleCd },
            ) {
                Icon(
                    imageVector = Icons.Outlined.Edit,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.scheduler_attention_edit_cta),
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            OutlinedButton(
                onClick = onCancelMessageClick,
                shape = CircleShape,
                border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("scheduler_attention_cancel_button")
                        .semantics { contentDescription = cancelMessageCd },
            ) {
                Icon(
                    imageVector = Icons.Outlined.Delete,
                    contentDescription = null,
                    tint = colors.error,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.scheduler_attention_cancel_cta),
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
                Text(stringResource(R.string.scheduler_sheet_dismiss))
            }
        }
    }
}

private fun launchExactAlarmSettings(
    context: Context,
    viewModel: SchedulerViewModel,
    errorMessage: String,
) {
    runCatching {
        context.startActivity(viewModel.createRequestExactAlarmIntent())
    }.onFailure { error ->
        if (error is CancellationException) throw error
        viewModel.onExactAlarmSettingsLaunchFailed(errorMessage)
    }
}

@Composable
@Suppress("CyclomaticComplexMethod", "LongParameterList")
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
    showBottomNavBar: Boolean = false,
    useInternalActionSheetOnCardTap: Boolean = true,
    confirmCancelInActionSheet: Boolean = true,
    modifier: Modifier = Modifier,
    onSaveScheduledSmsEditWithDetails: (
        (
            scheduleUuid: String,
            bodyText: String?,
            scheduledForEpochMillis: Long,
            subId: Int?,
            updateSubId: Boolean,
            simLabel: String?,
        ) -> Unit
    )? = null,
    onSaveScheduledSmsEditWithRecurrence: (
        (
            scheduleUuid: String,
            bodyText: String?,
            scheduledForEpochMillis: Long,
            subId: Int?,
            updateSubId: Boolean,
            simLabel: String?,
            recurrenceRule: String?,
            updateRecurrenceRule: Boolean,
        ) -> Unit
    )? = null,
    onRetryErrorClick: () -> Unit = {},
    onDismissErrorClick: () -> Unit = {},
    onSendNowScheduledSmsClick: ((String) -> Unit)? = null,
    onSkipNextScheduledSmsClick: ((String) -> Unit)? = null,
    onTogglePauseScheduledSmsClick: ((scheduleUuid: String, pause: Boolean) -> Unit)? = null,
    onSaveScheduledSmsEditWithRecurrenceEndRules: (
        (
            scheduleUuid: String,
            bodyText: String?,
            scheduledForEpochMillis: Long,
            subId: Int?,
            updateSubId: Boolean,
            simLabel: String?,
            recurrenceRule: String?,
            updateRecurrenceRule: Boolean,
            recurrenceEndEpochMillis: Long?,
            recurrenceMaxOccurrences: Int?,
            updateRecurrenceEndRules: Boolean,
        ) -> Unit
    )? = null,
    onDuplicateScheduledSmsClick: (
        (
            sourceScheduleUuid: String,
            bodyText: String?,
            scheduledForEpochMillis: Long,
            subId: Int?,
            updateSubId: Boolean,
            simLabel: String?,
            recurrenceRule: String?,
            updateRecurrenceRule: Boolean,
            recurrenceEndEpochMillis: Long?,
            recurrenceMaxOccurrences: Int?,
            updateRecurrenceEndRules: Boolean,
        ) -> Unit
    )? = null,
    onSearchQueryChange: (String) -> Unit = {},
    onClearSearchQuery: () -> Unit = { onSearchQueryChange("") },
    onSelectStatusFilter: (SchedulerStatusFilter) -> Unit = {},
    onResetSearchAndFilters: () -> Unit = {
        onClearSearchQuery()
        onSelectStatusFilter(SchedulerStatusFilter.ALL)
    },
    searchQuery: String = state.searchQuery,
    activeSheetUuid: String? = null,
    onActiveSheetUuidChange: ((String?) -> Unit)? = null,
    actionSheetDraftState: SchedulerActionSheetDraftState? = null,
    onActionSheetDraftStateChange: ((SchedulerActionSheetDraftState?) -> Unit)? = null,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    showStatusSnackbarFromState: Boolean = true,
    onSnoozeScheduledSmsClick: ((String) -> Unit)? = null,
    onSaveScheduledSmsEditWithConfirmation: (
        (
            scheduleUuid: String,
            bodyText: String?,
            scheduledForEpochMillis: Long,
            subId: Int?,
            updateSubId: Boolean,
            simLabel: String?,
            recurrenceRule: String?,
            updateRecurrenceRule: Boolean,
            recurrenceEndEpochMillis: Long?,
            recurrenceMaxOccurrences: Int?,
            updateRecurrenceEndRules: Boolean,
            askBeforeSending: Boolean,
            updateAskBeforeSending: Boolean,
        ) -> Unit
    )? = null,
    onDuplicateScheduledSmsWithConfirmationClick: (
        (
            sourceScheduleUuid: String,
            bodyText: String?,
            scheduledForEpochMillis: Long,
            subId: Int?,
            updateSubId: Boolean,
            simLabel: String?,
            recurrenceRule: String?,
            updateRecurrenceRule: Boolean,
            recurrenceEndEpochMillis: Long?,
            recurrenceMaxOccurrences: Int?,
            updateRecurrenceEndRules: Boolean,
            askBeforeSending: Boolean,
            updateAskBeforeSending: Boolean,
        ) -> Unit
    )? = null,
) {
    val accessibilityManager = LocalAccessibilityManager.current
    val latestOnDismissStatusMessage by rememberUpdatedState(onDismissStatusMessage)
    var localActiveSheetUuid by remember { mutableStateOf(initialSelectedScheduleUuid?.takeIf { it.isNotBlank() }) }
    val resolvedActiveSheetUuid =
        if (onActiveSheetUuidChange != null) activeSheetUuid else localActiveSheetUuid
    val setActiveSheetUuid: (String?) -> Unit = { nextUuid ->
        if (onActiveSheetUuidChange != null) {
            onActiveSheetUuidChange(nextUuid)
        } else {
            localActiveSheetUuid = nextUuid
        }
    }

    LaunchedEffect(initialSelectedScheduleUuid, onActiveSheetUuidChange) {
        if (onActiveSheetUuidChange == null) {
            val candidate = initialSelectedScheduleUuid?.takeIf { it.isNotBlank() }
            if (candidate != null) {
                localActiveSheetUuid = candidate
            }
        }
    }

    SearchFilterBackHandler(
        hasActiveQuery = searchQuery.isNotBlank(),
        hasActiveFilters = state.selectedStatusFilter != SchedulerStatusFilter.ALL,
        onClearQuery = onClearSearchQuery,
        onClearFilters = { onSelectStatusFilter(SchedulerStatusFilter.ALL) },
    )

    val activeSheetTarget =
        resolvedActiveSheetUuid?.let { uuid ->
            resolveActionSheetTarget(state, uuid)
        }
    val resolvedStatusMessage =
        resolveSchedulerStatusMessage(state.statusMessageDisplay, state.statusMessage)

    if (showStatusSnackbarFromState) {
        LaunchedEffect(resolvedStatusMessage, snackbarHostState) {
            val message = resolvedStatusMessage?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
            showAccessibleActionSnackbar(
                snackbarHostState = snackbarHostState,
                accessibilityManager = accessibilityManager,
                message = message,
            )
            latestOnDismissStatusMessage()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.surface,
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.testTag(SchedulerTestTags.SNACKBAR_HOST),
                )
            },
            floatingActionButton = {
                val fabLabel = stringResource(R.string.scheduler_fab_label)
                PrivateSmsExtendedFloatingActionButton(
                    onClick = onScheduleSmsClick,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("scheduler_new_sms_button")
                            .semantics { contentDescription = fabLabel },
                    icon = {
                        Icon(
                            imageVector = Icons.Outlined.Schedule,
                            contentDescription = null,
                        )
                    },
                    text = {
                        Text(
                            text = fabLabel,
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
                        modifier = Modifier.weight(1f),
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
                                contentDescription = stringResource(R.string.scheduler_nav_back_cd),
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Text(
                            text = stringResource(R.string.scheduler_top_bar_title),
                            style =
                                MaterialTheme.typography.titleLarge.copy(
                                    fontSize = 18.sp,
                                    lineHeight = 24.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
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
            val needsAttentionHeader =
                stringResource(R.string.scheduler_section_needs_attention_format, state.needsAttentionItems.size)
            val scheduledHeader =
                stringResource(R.string.scheduler_section_scheduled_format, state.scheduledItems.size)
            val sentHeader =
                stringResource(R.string.scheduler_section_sent_format, state.sentItems.size)
            val emptyTitle = stringResource(R.string.scheduler_empty_title)
            val emptyBody = stringResource(R.string.scheduler_empty_body)
            val errorStateTitle = stringResource(R.string.scheduler_error_state_title)
            val defaultLoadErrorMessage = stringResource(R.string.scheduler_error_load)
            val errorRetryLabel = stringResource(R.string.scheduler_error_retry_cta)
            val hasItems =
                state.needsAttentionItems.isNotEmpty() ||
                    state.scheduledItems.isNotEmpty() ||
                    state.sentItems.isNotEmpty()
            val hasErrorMessage = state.errorMessageRes != null || !state.errorMessage.isNullOrBlank()
            val resolvedErrorMessage =
                state.errorMessageRes?.let { stringResource(it) }
                    ?: state.errorMessage?.takeIf { it.isNotBlank() }
            val showFullErrorState = !hasItems && !state.isLoading && state.hasLoadError
            val showFilteredEmptyState =
                !hasItems &&
                    !state.isLoading &&
                    !state.hasLoadError &&
                    (state.isFilteredEmpty || (state.totalQueueCount > 0 && state.hasActiveSearchOrFilter))
            val showSearchAndFilterControls =
                !showFullErrorState &&
                    (state.hasAnyQueueItems || state.hasActiveSearchOrFilter || searchQuery.isNotBlank() || state.isFilteredEmpty)
            val resolvedFilterCounts = resolveEffectiveFilterCounts(state)
            LazyColumn(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (showSearchAndFilterControls) {
                    item(
                        key = "scheduler_search_and_filters",
                        contentType = SchedulerListContentType.SEARCH_AND_FILTERS,
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            SchedulerSearchBar(
                                query = searchQuery,
                                onQueryChange = onSearchQueryChange,
                                onClearQuery = onClearSearchQuery,
                            )
                            SchedulerStatusFilterRow(
                                selectedFilter = state.selectedStatusFilter,
                                counts = resolvedFilterCounts,
                                onSelectFilter = onSelectStatusFilter,
                            )
                        }
                    }
                }
                if (!resolvedErrorMessage.isNullOrBlank() && !showFullErrorState) {
                    item(
                        key = "scheduler_error_banner",
                        contentType = SchedulerListContentType.ERROR_BANNER,
                    ) {
                        RetryDismissErrorBanner(
                            message = resolvedErrorMessage,
                            canRetry = state.canRetryError,
                            onRetry = onRetryErrorClick,
                            onDismiss = onDismissErrorClick,
                            retryLabel = stringResource(R.string.scheduler_error_retry_cta),
                            dismissLabel = stringResource(R.string.scheduler_error_dismiss_cta),
                            bannerTestTag = "scheduler_error_banner",
                            retryButtonTestTag = "scheduler_error_retry_button",
                            dismissButtonTestTag = "scheduler_error_dismiss_button",
                        )
                    }
                }
                scheduleStatusBanners(
                    canScheduleExactAlarms = state.canScheduleExactAlarms,
                    isDirectBootReady = state.isDirectBootReady,
                    exactAlarmBannerKey = "exact_alarm_banner",
                    directBootStripKey = "direct_boot_strip",
                    onAllowExactTimingClick = onAllowExactTimingClick,
                )

                scheduleNeedsAttentionSection(
                    items = state.needsAttentionItems,
                    headerTitle = needsAttentionHeader,
                    keys =
                        ScheduleNeedsAttentionSectionKeys(
                            headerKey = "needs_attention_header",
                            itemKeyPrefix = "needs_attention_",
                        ),
                    retryingScheduleUuids = state.retryingScheduleUuids,
                    onRetryFailedPartsClick = onRetryFailedPartsClick,
                    onEditOrCancelClick = { uuid ->
                        onEditOrCancelClick?.invoke(uuid)
                        if (useInternalActionSheetOnCardTap) {
                            setActiveSheetUuid(uuid)
                        }
                    },
                )

                if (state.scheduledItems.isNotEmpty()) {
                    scheduleSectionHeaderItem(
                        key = "scheduled_header",
                        title = scheduledHeader,
                    )
                    items(
                        items = state.scheduledItems,
                        key = { "scheduled_${it.scheduleUuid}" },
                        contentType = { SchedulerListContentType.SCHEDULED_QUEUE_CARD },
                    ) { scheduled ->
                        val hasHubScheduleActions =
                            onSendNowScheduledSmsClick != null ||
                                onSkipNextScheduledSmsClick != null ||
                                onTogglePauseScheduledSmsClick != null ||
                                onDuplicateScheduledSmsClick != null
                        val cardOpensActionSheet = useInternalActionSheetOnCardTap || hasHubScheduleActions
                        ScheduledQueueCard(
                            item = scheduled,
                            onClick =
                                if (cardOpensActionSheet) {
                                    { setActiveSheetUuid(scheduled.scheduleUuid) }
                                } else {
                                    null
                                },
                            onSendNowClick =
                                if (scheduled.isAwaitingConfirmation && onSendNowScheduledSmsClick != null) {
                                    { onSendNowScheduledSmsClick(scheduled.scheduleUuid) }
                                } else {
                                    null
                                },
                            onSnoozeClick =
                                if (scheduled.isAwaitingConfirmation && onSnoozeScheduledSmsClick != null) {
                                    { onSnoozeScheduledSmsClick(scheduled.scheduleUuid) }
                                } else {
                                    null
                                },
                            onEditClick =
                                if (scheduled.isEditable && (!cardOpensActionSheet || scheduled.isAwaitingConfirmation)) {
                                    { onEditScheduledSmsClick(scheduled.scheduleUuid) }
                                } else {
                                    null
                                },
                            onCancelClick =
                                if (scheduled.isEditable && (!cardOpensActionSheet || scheduled.isAwaitingConfirmation)) {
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
                    scheduleSectionHeaderItem(
                        key = "sent_header",
                        title = sentHeader,
                    )
                    items(
                        items = state.sentItems,
                        key = { "sent_${it.scheduleUuid}" },
                        contentType = { SchedulerListContentType.SCHEDULED_QUEUE_CARD },
                    ) { sent ->
                        ScheduledQueueCard(
                            item = sent,
                            onClick = { setActiveSheetUuid(sent.scheduleUuid) },
                        )
                    }
                }

                if (!hasItems) {
                    when {
                        state.isLoading -> {
                            item(
                                key = "scheduler_loading_state",
                                contentType = SchedulerListContentType.LOADING_STATE,
                            ) {
                                AccessibleStatePlaceholder(
                                    kind = AccessibleStatePlaceholderKind.Loading,
                                    message = stringResource(R.string.scheduler_loading_message),
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 16.dp)
                                            .testTag("scheduler_loading_state"),
                                )
                            }
                        }

                        state.hasLoadError -> {
                            item(
                                key = "scheduler_error_state",
                                contentType = SchedulerListContentType.ERROR_STATE,
                            ) {
                                AccessibleStatePlaceholder(
                                    kind = AccessibleStatePlaceholderKind.Error,
                                    title = errorStateTitle,
                                    message = resolvedErrorMessage ?: defaultLoadErrorMessage,
                                    icon = Icons.Outlined.ErrorOutline,
                                    titleIsHeading = true,
                                    actionLabel = errorRetryLabel,
                                    onActionClick = onRetryErrorClick,
                                    actionTestTag = "scheduler_error_state_retry_button",
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 16.dp)
                                            .testTag("scheduler_error_state"),
                                )
                            }
                        }

                        showFilteredEmptyState -> {
                            item(
                                key = "scheduler_filtered_empty_state",
                                contentType = SchedulerListContentType.FILTERED_EMPTY_STATE,
                            ) {
                                SchedulerFilteredEmptyState(
                                    onResetClick = onResetSearchAndFilters,
                                )
                            }
                        }

                        !hasErrorMessage -> {
                            scheduleEmptyStateItem(
                                key = "empty_scheduler_state",
                                title = emptyTitle,
                                body = emptyBody,
                                cardTestTag = "scheduler_empty_state_card",
                            )
                        }
                    }
                }
            }
        }

        if (activeSheetTarget != null) {
            ScheduledMessageActionSheet(
                target = activeSheetTarget,
                availableSims = state.availableSims,
                confirmCancelInternally = confirmCancelInActionSheet,
                draftState = actionSheetDraftState,
                onDraftStateChange = onActionSheetDraftStateChange,
                onDismiss = { setActiveSheetUuid(null) },
                onConfirmCancel = { uuid ->
                    onCancelScheduledSmsClick?.invoke(uuid)
                },
                onEditInComposer = onEditScheduledSmsClick,
                onSaveEdit = onSaveScheduledSmsEdit,
                onSaveEditWithDetails = onSaveScheduledSmsEditWithDetails,
                onSaveEditWithRecurrence = onSaveScheduledSmsEditWithRecurrence,
                onSendNow = onSendNowScheduledSmsClick,
                onSnooze = onSnoozeScheduledSmsClick,
                onSkipNext = onSkipNextScheduledSmsClick,
                onTogglePause = onTogglePauseScheduledSmsClick,
                onSaveEditWithRecurrenceEndRules = onSaveScheduledSmsEditWithRecurrenceEndRules,
                onSaveEditWithConfirmation = onSaveScheduledSmsEditWithConfirmation,
                onDuplicate = onDuplicateScheduledSmsClick,
                onDuplicateWithConfirmation = onDuplicateScheduledSmsWithConfirmationClick,
            )
        }
    }
}

internal fun resolveActionSheetTarget(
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
    state.sentItems.firstOrNull { it.scheduleUuid == scheduleUuid }?.let { item ->
        return ScheduledMessageActionSheetTarget(
            scheduleUuid = item.scheduleUuid,
            recipientTitle = item.recipientTitle,
            scheduleSubtitle = item.timingSubtitle.substringBefore(" · "),
            bodyText = item.bodyPreview,
            scheduledForEpochMillis = item.scheduledForEpochMillis,
            subId = item.subId,
            simLabel = item.simBadgeLabel,
            recurrenceRule = item.recurrenceRule,
            isMms = item.isMms,
            mmsSubject = item.mmsSubject,
            attachmentCount = item.attachmentCount,
            groupRecipientCount = item.groupRecipientCount,
            isPaused = false,
            isPending = false,
            isSentHistory = true,
        )
    }
    return null
}

@Composable
internal fun resolveScheduledTimingSubtitle(item: ScheduledQueueItemUiModel): String =
    when (val display = item.timingDisplay) {
        null -> item.timingSubtitle
        is ScheduledTimingDisplay.Sending ->
            stringResource(R.string.scheduler_timing_sending_format, display.formattedTime)
        is ScheduledTimingDisplay.AwaitingConfirmation ->
            stringResource(R.string.scheduler_timing_awaiting_confirmation_format, display.formattedTime)
        is ScheduledTimingDisplay.Paused ->
            stringResource(R.string.scheduler_timing_paused_format, display.formattedTime)
        is ScheduledTimingDisplay.ApproximateWindow ->
            stringResource(R.string.scheduler_timing_approximate_format, display.formattedTime)
        is ScheduledTimingDisplay.ExactTime ->
            stringResource(R.string.scheduler_timing_exact_format, display.formattedTime)
        is ScheduledTimingDisplay.Sent ->
            pluralStringResource(
                R.plurals.scheduler_sent_sms_parts,
                display.totalParts,
                display.formattedTime,
                display.totalParts,
            )
        is ScheduledTimingDisplay.SentMms ->
            stringResource(R.string.scheduler_sent_mms_format, display.formattedTime)
    }

@Composable
private fun ScheduledQueueCard(
    item: ScheduledQueueItemUiModel,
    onClick: (() -> Unit)? = null,
    onSendNowClick: (() -> Unit)? = null,
    onSnoozeClick: (() -> Unit)? = null,
    onEditClick: (() -> Unit)? = null,
    onCancelClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val resolvedTimingSubtitle = resolveScheduledTimingSubtitle(item)
    val trimmedSimBadge = item.simBadgeLabel?.trim()?.takeIf { it.isNotEmpty() }
    val trimmedRecurrenceBadge = item.recurrenceBadgeLabel?.trim()?.takeIf { it.isNotEmpty() }
    val manageDescription =
        stringResource(
            R.string.scheduler_queue_card_manage_cd_format,
            item.recipientTitle,
        )
    val baseCardContentDescription =
        stringResource(
            R.string.scheduler_content_description_pair_format,
            manageDescription,
            resolvedTimingSubtitle,
        )
    val withSimContentDescription =
        if (trimmedSimBadge != null) {
            stringResource(
                R.string.scheduler_content_description_pair_format,
                baseCardContentDescription,
                trimmedSimBadge,
            )
        } else {
            baseCardContentDescription
        }
    val cardContentDescription =
        if (trimmedRecurrenceBadge != null) {
            stringResource(
                R.string.scheduler_content_description_pair_format,
                withSimContentDescription,
                trimmedRecurrenceBadge,
            )
        } else {
            withSimContentDescription
        }
    val shape = MaterialTheme.shapes.large
    val border =
        BorderStroke(
            width = 1.dp,
            color = LocalPrivateSmsExtendedColors.current.controlBorder,
        )

    val hasFooterActions =
        onSendNowClick != null || onSnoozeClick != null || onEditClick != null || onCancelClick != null

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = border,
    ) {
        AccessibleActionRowLayout(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
            horizontalSpacing = 0.dp,
            footer =
                if (hasFooterActions) {
                    {
                        Spacer(modifier = Modifier.height(10.dp))
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (onSendNowClick != null) {
                                val sendNowCd =
                                    stringResource(R.string.scheduler_queue_card_send_now_cd_format, item.recipientTitle)
                                Button(
                                    onClick = onSendNowClick,
                                    shape = CircleShape,
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("scheduled_send_now_${item.scheduleUuid}")
                                            .semantics { contentDescription = sendNowCd },
                                ) {
                                    Text(stringResource(R.string.scheduler_queue_card_send_now_cta))
                                }
                            }
                            if (onSnoozeClick != null) {
                                val snoozeCd =
                                    stringResource(R.string.scheduler_queue_card_snooze_cd_format, item.recipientTitle)
                                OutlinedButton(
                                    onClick = onSnoozeClick,
                                    shape = CircleShape,
                                    border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("scheduled_snooze_${item.scheduleUuid}")
                                            .semantics { contentDescription = snoozeCd },
                                ) {
                                    Text(stringResource(R.string.scheduler_queue_card_snooze_cta))
                                }
                            }
                            if (onEditClick != null) {
                                val editCd =
                                    stringResource(R.string.scheduler_queue_card_edit_cd_format, item.recipientTitle)
                                OutlinedButton(
                                    onClick = onEditClick,
                                    shape = CircleShape,
                                    border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("scheduled_edit_${item.scheduleUuid}")
                                            .semantics { contentDescription = editCd },
                                ) {
                                    Text(stringResource(R.string.scheduler_queue_card_edit_cta))
                                }
                            }
                            if (onCancelClick != null) {
                                val cancelCd =
                                    stringResource(R.string.scheduler_queue_card_cancel_cd_format, item.recipientTitle)
                                TextButton(
                                    onClick = onCancelClick,
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("scheduled_cancel_${item.scheduleUuid}")
                                            .semantics { contentDescription = cancelCd },
                                ) {
                                    Text(
                                        text = stringResource(R.string.scheduler_queue_card_cancel_cta),
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    }
                } else {
                    null
                },
        ) { primaryModifier ->
            ScheduledQueueCardContent(
                item = item,
                onClick = onClick,
                cardContentDescription = cardContentDescription,
                primaryModifier = primaryModifier,
            )
        }
    }
}

@Composable
private fun ScheduledQueueCardStatusBadges(
    item: ScheduledQueueItemUiModel,
    trimmedRecurrenceBadge: String?,
) {
    if (trimmedRecurrenceBadge != null) {
        Surface(
            modifier = Modifier.testTag("scheduled_recurrence_badge_${item.scheduleUuid}"),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.tertiaryContainer,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Repeat,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = trimmedRecurrenceBadge,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
        }
    }
    if (item.isAwaitingConfirmation) {
        Surface(
            modifier = Modifier.testTag("scheduled_awaiting_confirmation_badge_${item.scheduleUuid}"),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
        ) {
            Text(
                text = stringResource(R.string.scheduler_awaiting_confirmation_badge),
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
    }
    if (item.isPaused) {
        Surface(
            modifier = Modifier.testTag("scheduled_paused_badge_${item.scheduleUuid}"),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Text(
                text = stringResource(R.string.scheduler_paused_badge),
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun ScheduledQueueCardContent(
    item: ScheduledQueueItemUiModel,
    onClick: (() -> Unit)?,
    cardContentDescription: String,
    primaryModifier: Modifier,
) {
    val isInteractive = onClick != null
    val primaryRowModifier =
        primaryModifier
            .heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.small)
            .let { base ->
                if (onClick != null) {
                    base
                        .clickable(role = Role.Button, onClick = onClick)
                        .semantics { contentDescription = cardContentDescription }
                } else {
                    base
                }
            }.testTag("scheduled_queue_card_${item.scheduleUuid}")
    Row(
        modifier = primaryRowModifier,
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val trimmedSimBadge = item.simBadgeLabel?.trim()?.takeIf { it.isNotEmpty() }
            val trimmedRecurrenceBadge = item.recurrenceBadgeLabel?.trim()?.takeIf { it.isNotEmpty() }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = item.recipientTitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (item.isMms) {
                    Surface(
                        modifier = Modifier.testTag("scheduled_mms_badge_${item.scheduleUuid}"),
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Text(
                            text = stringResource(R.string.scheduler_mms_badge),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
                if (trimmedSimBadge != null) {
                    SimBadgePill(
                        label = trimmedSimBadge,
                        modifier = Modifier.testTag("scheduled_sim_badge_${item.scheduleUuid}"),
                    )
                }
                ScheduledQueueCardStatusBadges(
                    item = item,
                    trimmedRecurrenceBadge = trimmedRecurrenceBadge,
                )
            }
            Text(
                text = resolveScheduledTimingSubtitle(item),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!item.recurrenceProgressLabel.isNullOrBlank()) {
                Text(
                    text = item.recurrenceProgressLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("scheduled_recurrence_progress_${item.scheduleUuid}"),
                )
            }
            if (!item.mmsSubject.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.scheduler_mms_subject_format, item.mmsSubject),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = adaptiveMaxLines(),
                    overflow = adaptiveTextOverflow(),
                    modifier = Modifier.testTag("scheduled_mms_subject_${item.scheduleUuid}"),
                )
            }
            val mmsMetaSummary =
                buildList {
                    if (item.groupRecipientCount > 1) {
                        add(
                            stringResource(
                                R.string.scheduler_group_mms_badge_format,
                                item.groupRecipientCount,
                            ),
                        )
                    }
                    if (item.attachmentCount > 0) {
                        add(
                            pluralStringResource(
                                R.plurals.scheduler_mms_attachments_count,
                                item.attachmentCount,
                                item.attachmentCount,
                            ),
                        )
                    }
                }
            if (mmsMetaSummary.isNotEmpty()) {
                Text(
                    text = mmsMetaSummary.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("scheduled_mms_meta_${item.scheduleUuid}"),
                )
            }
            if (item.bodyPreview.isNotBlank()) {
                Text(
                    text = item.bodyPreview,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("scheduled_body_preview_${item.scheduleUuid}"),
                )
            }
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
}

internal enum class SchedulerListContentType {
    SEARCH_AND_FILTERS,
    ERROR_BANNER,
    STATUS_BANNER,
    SCHEDULED_QUEUE_CARD,
    LOADING_STATE,
    ERROR_STATE,
    FILTERED_EMPTY_STATE,
}
