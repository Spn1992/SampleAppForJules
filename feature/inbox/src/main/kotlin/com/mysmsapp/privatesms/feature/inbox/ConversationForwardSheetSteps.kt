package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveRowSurface
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot

@Suppress("LongParameterList")
@Composable
internal fun ForwardNonPickingPhaseContent(
    phase: ForwardSheetPhase,
    sessionState: ConversationForwardSessionState?,
    selectedCount: Int,
    onConfirmVaultBoundary: () -> Unit,
    onSelectSim: (Int) -> Unit,
    onCancelGuardStep: () -> Unit,
    onSendNow: () -> Unit,
    onRetryFailed: () -> Unit,
    onKeepOpenDuringDispatch: () -> Unit,
    onForceDismiss: () -> Unit,
) {
    when (phase) {
        ForwardSheetPhase.PICKING -> Unit
        ForwardSheetPhase.VAULT_BOUNDARY_CONFIRM ->
            ForwardVaultBoundaryStep(
                onConfirm = onConfirmVaultBoundary,
                onCancel = onCancelGuardStep,
            )
        ForwardSheetPhase.SIM_SELECTION ->
            ForwardSimSelectionStep(
                availableSims = sessionState?.availableSims.orEmpty(),
                onSelectSim = onSelectSim,
                onCancel = onCancelGuardStep,
            )
        ForwardSheetPhase.COUNTDOWN ->
            ForwardCountdownStep(
                countdown =
                    sessionState?.countdown
                        ?: ForwardCountdownUiState(
                            remainingSeconds = 1,
                            totalSeconds = 1,
                            targetCount = selectedCount,
                        ),
                onSendNow = onSendNow,
                onCancel = onCancelGuardStep,
            )
        ForwardSheetPhase.DISPATCHING ->
            ForwardDispatchProgressStep(
                progress =
                    sessionState?.progress
                        ?: ForwardProgressUiState(
                            completedCount = 0,
                            totalCount = selectedCount.coerceAtLeast(1),
                        ),
                showInFlightDismissWarning = sessionState?.showInFlightDismissWarning == true,
                onKeepOpen = onKeepOpenDuringDispatch,
                onDismissAnyway = onForceDismiss,
            )
        ForwardSheetPhase.PARTIAL_FAILURE ->
            ForwardPartialFailureStep(
                sentCount = sessionState?.sentCount ?: 0,
                totalTargetCount = sessionState?.totalTargetCount ?: 0,
                abortedErrorMessage = sessionState?.abortedErrorMessage,
                failedTargets = sessionState?.failedTargets.orEmpty(),
                onRetryFailed = onRetryFailed,
                onDismiss = onForceDismiss,
            )
    }
}

@Suppress("LongParameterList")
internal fun handleForwardChatRowClick(
    chat: ForwardRecentChatItem,
    payload: PendingForwardPayload,
    multiSelectEnabled: Boolean,
    effectiveCap: Int,
    onSelectChat: (ForwardRecentChatItem, PendingForwardPayload) -> Unit,
    onToggleChatSelection: ((ForwardRecentChatItem) -> Unit)?,
    localSelectedChats: LinkedHashMap<String, ForwardRecentChatItem>,
    onUpdateLocalSelection: (LinkedHashMap<String, ForwardRecentChatItem>) -> Unit,
) {
    if (!multiSelectEnabled) {
        onSelectChat(chat, payload)
        return
    }
    if (onToggleChatSelection != null) {
        onToggleChatSelection(chat)
        return
    }
    val key = forwardSelectionKey(chat)
    val updated = LinkedHashMap(localSelectedChats)
    if (updated.containsKey(key)) {
        updated.remove(key)
        onUpdateLocalSelection(updated)
    } else if (updated.size < effectiveCap) {
        updated[key] = chat
        onUpdateLocalSelection(updated)
    }
}

@Composable
internal fun ForwardEmptyStateNotice(searchQuery: String) {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 24.dp)
                .semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                }.testTag(ConversationForwardSheetTestTags.EMPTY_STATE),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text =
                stringResource(
                    if (searchQuery.isBlank()) {
                        R.string.inbox_forward_empty_recent
                    } else {
                        R.string.inbox_forward_empty_search
                    },
                ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun ForwardVaultBoundaryStep(
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .testTag(ConversationForwardSheetTestTags.VAULT_WARNING_STEP),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.LockOpen,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(24.dp),
            )
            Text(
                text = stringResource(R.string.inbox_forward_vault_warning_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
        }
        Text(
            text = stringResource(R.string.inbox_forward_vault_warning_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier =
                Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onCancel,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ConversationForwardSheetTestTags.VAULT_WARNING_CANCEL_BUTTON),
            ) {
                Text(text = stringResource(R.string.inbox_forward_vault_warning_cancel))
            }
            Button(
                onClick = onConfirm,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ConversationForwardSheetTestTags.VAULT_WARNING_CONFIRM_BUTTON),
            ) {
                Text(text = stringResource(R.string.inbox_forward_vault_warning_confirm))
            }
        }
    }
}

@Composable
internal fun ForwardSimSelectionStep(
    availableSims: List<ActiveSimSlot>,
    onSelectSim: (Int) -> Unit,
    onCancel: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .testTag(ConversationForwardSheetTestTags.SIM_SELECTION_STEP),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.inbox_forward_sim_select_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = stringResource(R.string.inbox_forward_sim_select_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (availableSims.isEmpty()) {
            Text(
                text = stringResource(R.string.inbox_forward_sim_select_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag(ConversationForwardSheetTestTags.SIM_SELECTION_EMPTY_STATE),
            )
        } else {
            availableSims.forEach { sim ->
                PrivateSmsInteractiveRowSurface(
                    onClick = { onSelectSim(sim.subscriptionId) },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(ConversationForwardSheetTestTags.simOption(sim.subscriptionId)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.SimCard,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = sim.chipLabel,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                            )
                            val number = sim.phoneNumber?.trim().orEmpty()
                            if (number.isNotEmpty()) {
                                Text(
                                    text = number,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            OutlinedButton(
                onClick = onCancel,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ConversationForwardSheetTestTags.SIM_SELECTION_CANCEL_BUTTON),
            ) {
                Text(text = stringResource(R.string.inbox_forward_sim_select_cancel))
            }
        }
    }
}

@Composable
internal fun ForwardCountdownStep(
    countdown: ForwardCountdownUiState,
    onSendNow: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .testTag(ConversationForwardSheetTestTags.COUNTDOWN_STEP),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Timer,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
            Text(
                text = stringResource(R.string.inbox_forward_countdown_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
        }
        Text(
            text =
                pluralStringResource(
                    R.plurals.inbox_forward_countdown_status,
                    countdown.targetCount,
                    countdown.targetCount,
                    countdown.remainingSeconds,
                ),
            style = MaterialTheme.typography.bodyLarge,
            modifier =
                Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag(ConversationForwardSheetTestTags.COUNTDOWN_TEXT),
        )
        val fraction =
            if (countdown.totalSeconds > 0) {
                (countdown.remainingSeconds.toFloat() / countdown.totalSeconds.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
        AccessibleProgressIndicator(
            contentDescription = stringResource(R.string.inbox_forward_countdown_progress_cd),
            modifier = Modifier.fillMaxWidth(),
            variant = AccessibleProgressIndicatorVariant.Linear,
            progress = { fraction },
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onCancel,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ConversationForwardSheetTestTags.COUNTDOWN_CANCEL_BUTTON),
            ) {
                Text(text = stringResource(R.string.inbox_forward_countdown_cancel))
            }
            Button(
                onClick = onSendNow,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ConversationForwardSheetTestTags.COUNTDOWN_SEND_NOW_BUTTON),
            ) {
                Text(text = stringResource(R.string.inbox_forward_countdown_send_now))
            }
        }
    }
}

@Composable
internal fun ForwardDispatchProgressStep(
    progress: ForwardProgressUiState,
    showInFlightDismissWarning: Boolean,
    onKeepOpen: () -> Unit,
    onDismissAnyway: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp)
                .testTag(ConversationForwardSheetTestTags.PROGRESS_STEP),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.inbox_forward_progress_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() },
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AccessibleProgressIndicator(
                contentDescription = stringResource(R.string.inbox_forward_progress_cd),
            )
            Text(
                text =
                    stringResource(
                        R.string.inbox_forward_progress_status,
                        progress.completedCount,
                        progress.totalCount,
                    ),
                style = MaterialTheme.typography.bodyLarge,
                modifier =
                    Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag(ConversationForwardSheetTestTags.PROGRESS_TEXT),
            )
        }
        val fraction =
            if (progress.totalCount > 0) {
                (progress.completedCount.toFloat() / progress.totalCount.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
        AccessibleProgressIndicator(
            contentDescription = stringResource(R.string.inbox_forward_progress_cd),
            modifier = Modifier.fillMaxWidth(),
            variant = AccessibleProgressIndicatorVariant.Linear,
            progress = { fraction },
        )
        if (showInFlightDismissWarning) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(ConversationForwardSheetTestTags.IN_FLIGHT_DISMISS_WARNING),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.inbox_forward_in_flight_dismiss_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TextButton(
                            onClick = onKeepOpen,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(text = stringResource(R.string.inbox_forward_in_flight_keep_open))
                        }
                        PrivateSmsOutlinedButton(
                            onClick = onDismissAnyway,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSecondaryContainer),
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(ConversationForwardSheetTestTags.IN_FLIGHT_DISMISS_ANYWAY_BUTTON),
                        ) {
                            Text(text = stringResource(R.string.inbox_forward_in_flight_close_anyway))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ForwardPartialFailureStep(
    sentCount: Int,
    totalTargetCount: Int,
    abortedErrorMessage: String?,
    failedTargets: List<ForwardFailedTargetUiItem>,
    onRetryFailed: () -> Unit,
    onDismiss: () -> Unit,
) {
    val allFailed = sentCount == 0
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .testTag(ConversationForwardSheetTestTags.FAILURE_STEP),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(24.dp),
            )
            Text(
                text =
                    stringResource(
                        if (allFailed) {
                            R.string.inbox_forward_failure_all_title
                        } else {
                            R.string.inbox_forward_failure_title
                        },
                    ),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
        }
        val summaryText =
            abortedErrorMessage
                ?: if (allFailed) {
                    pluralStringResource(
                        R.plurals.inbox_forward_failure_all_subtitle,
                        failedTargets.size.coerceAtLeast(totalTargetCount),
                        failedTargets.size.coerceAtLeast(totalTargetCount),
                    )
                } else {
                    stringResource(
                        R.string.inbox_forward_failure_partial_subtitle,
                        sentCount,
                        totalTargetCount,
                    )
                }
        Text(
            text = summaryText,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        HorizontalDivider()
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(ConversationForwardSheetTestTags.FAILURE_LIST),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            failedTargets.forEach { item ->
                key(forwardSelectionKey(item.target)) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag(ConversationForwardSheetTestTags.failedTargetRow(item.target.threadKey)),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = item.target.displayLabel,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = item.localizedReason,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ConversationForwardSheetTestTags.DISMISS_FAILURE_BUTTON),
            ) {
                Text(text = stringResource(R.string.inbox_forward_failure_close_cta))
            }
            if (failedTargets.isNotEmpty()) {
                Button(
                    onClick = onRetryFailed,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(ConversationForwardSheetTestTags.RETRY_FAILED_BUTTON),
                ) {
                    Text(text = stringResource(R.string.inbox_forward_retry_failed_cta))
                }
            }
        }
    }
}
