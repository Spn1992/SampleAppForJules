package com.mysmsapp.privatesms.feature.scheduler

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageCardUiModel
import com.mysmsapp.privatesms.core.designsystem.component.SegmentStatusRowUiModel
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.ReconcileReason
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsSegmentSplitter
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class SchedulerViewModel
    @Inject
    constructor(
        private val ledgerDao: ScheduledMessageLedgerDao,
        private val coordinator: DirectBootScheduleCoordinator,
        private val radioDispatcher: ScheduledSmsRadioDispatcher,
        private val exactAlarmCapability: ExactAlarmCapability,
    ) : ViewModel() {
        private val timeFormatter: DateTimeFormatter =
            DateTimeFormatter.ofPattern("h:mm a", Locale.US)
        private val dateTimeFormatter: DateTimeFormatter =
            DateTimeFormatter.ofPattern("MMM d, h:mm a", Locale.US)

        val uiState: StateFlow<SchedulerUiState> =
            combine(
                ledgerDao.observeAllWithParts(),
                coordinator.canScheduleExactAlarms,
                coordinator.armedDirectBootCount,
            ) { allMessages, canExact, armedCount ->
                buildSchedulerUiState(
                    allMessages = allMessages,
                    canScheduleExactAlarms = canExact,
                    armedDirectBootCount = armedCount,
                )
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue =
                    SchedulerUiState(
                        isLoading = true,
                        canScheduleExactAlarms = exactAlarmCapability.canScheduleExactAlarms(),
                    ),
            )

        fun onForegroundResume() {
            viewModelScope.launch {
                coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME)
            }
        }

        fun onRetryFailedParts(scheduleUuid: String) {
            viewModelScope.launch {
                radioDispatcher.retryFailedParts(scheduleUuid)
            }
        }

        fun onCancelScheduledMessage(scheduleUuid: String) {
            viewModelScope.launch {
                radioDispatcher.cancelScheduledMessage(scheduleUuid)
            }
        }

        fun onUpdateScheduledMessage(
            scheduleUuid: String,
            bodyText: String,
            scheduledForEpochMillis: Long,
        ) {
            viewModelScope.launch {
                val existing = ledgerDao.getWithParts(scheduleUuid)?.message ?: return@launch
                radioDispatcher.scheduleMessage(
                    scheduleUuid = existing.scheduleUuid,
                    conversationId = existing.conversationId,
                    recipientAddress = existing.recipientAddress,
                    recipientDisplayName = existing.recipientDisplayName,
                    bodyText = bodyText,
                    subId = existing.subId,
                    simLabel = existing.simLabel,
                    scheduledForEpochMillis = scheduledForEpochMillis,
                )
            }
        }

        fun createRequestExactAlarmIntent(): Intent = exactAlarmCapability.createRequestExactAlarmIntent()

        private fun buildSchedulerUiState(
            allMessages: List<ScheduledMessageWithParts>,
            canScheduleExactAlarms: Boolean,
            armedDirectBootCount: Int,
        ): SchedulerUiState {
            val needsAttention = mutableListOf<NeedsAttentionMessageCardUiModel>()
            val scheduled = mutableListOf<ScheduledQueueItemUiModel>()
            val sent = mutableListOf<ScheduledQueueItemUiModel>()
            val editableDetails = mutableMapOf<String, ScheduledMessageActionSheetTarget>()

            for (bundle in allMessages) {
                val state =
                    runCatching { ScheduledMessageState.valueOf(bundle.message.state) }
                        .getOrDefault(ScheduledMessageState.SCHEDULED)
                val orderedParts = bundle.orderedParts
                val totalParts = orderedParts.size.coerceAtLeast(1)
                val sentPartCount =
                    orderedParts.count {
                        it.state == ScheduledMessagePartState.SENT.name
                    }
                val recipientTitle =
                    bundle.message.recipientDisplayName.ifBlank {
                        bundle.message.recipientAddress
                    }

                when (state) {
                    ScheduledMessageState.NEEDS_ATTENTION,
                    ScheduledMessageState.FAILED,
                    -> {
                        val scriptTag =
                            if (SmsSegmentSplitter.isUnicodeUcs2(bundle.message.bodyText)) {
                                "Unicode"
                            } else {
                                "SMS"
                            }
                        val formattedTime = formatDateTime(bundle.message.scheduledForEpochMillis)
                        needsAttention +=
                            NeedsAttentionMessageCardUiModel(
                                scheduleUuid = bundle.message.scheduleUuid,
                                recipientTitle = recipientTitle,
                                simBadgeLabel = bundle.message.simLabel,
                                scheduleSubtitle =
                                    "$formattedTime · $scriptTag " +
                                        "($totalParts SMS ${if (totalParts == 1) "part" else "parts"})",
                                segments = orderedParts.map { part -> toSegmentRow(part, totalParts) },
                            )
                        editableDetails[bundle.message.scheduleUuid] =
                            ScheduledMessageActionSheetTarget(
                                scheduleUuid = bundle.message.scheduleUuid,
                                recipientTitle = recipientTitle,
                                scheduleSubtitle = formattedTime,
                                bodyText = bundle.message.bodyText,
                                scheduledForEpochMillis = bundle.message.scheduledForEpochMillis,
                                sentPartCount = sentPartCount,
                            )
                    }

                    ScheduledMessageState.SCHEDULED,
                    ScheduledMessageState.SENDING,
                    -> {
                        val formattedTime = formatDateTime(bundle.message.scheduledForEpochMillis)
                        val timingLabel =
                            if (state == ScheduledMessageState.SENDING) {
                                "$formattedTime · Sending to cellular radio"
                            } else if (!canScheduleExactAlarms || !bundle.message.exactAlarmGranted) {
                                "$formattedTime · Approximate window (±10 min)"
                            } else {
                                "$formattedTime · Exact alarm"
                            }
                        scheduled +=
                            ScheduledQueueItemUiModel(
                                scheduleUuid = bundle.message.scheduleUuid,
                                recipientTitle = recipientTitle,
                                timingSubtitle = timingLabel,
                                simBadgeLabel = bundle.message.simLabel,
                            )
                        editableDetails[bundle.message.scheduleUuid] =
                            ScheduledMessageActionSheetTarget(
                                scheduleUuid = bundle.message.scheduleUuid,
                                recipientTitle = recipientTitle,
                                scheduleSubtitle = formattedTime,
                                bodyText = bundle.message.bodyText,
                                scheduledForEpochMillis = bundle.message.scheduledForEpochMillis,
                                sentPartCount = sentPartCount,
                            )
                    }

                    ScheduledMessageState.SENT -> {
                        sent +=
                            ScheduledQueueItemUiModel(
                                scheduleUuid = bundle.message.scheduleUuid,
                                recipientTitle = recipientTitle,
                                timingSubtitle =
                                    "${formatDateTime(bundle.message.updatedAtEpochMillis)} · " +
                                        "Sent ($totalParts SMS ${if (totalParts == 1) "part" else "parts"})",
                                simBadgeLabel = bundle.message.simLabel,
                            )
                    }
                }
            }

            return SchedulerUiState(
                isLoading = false,
                canScheduleExactAlarms = canScheduleExactAlarms,
                isDirectBootReady = true,
                armedDirectBootCount = armedDirectBootCount,
                needsAttentionItems = needsAttention,
                scheduledItems = scheduled,
                sentItems = sent,
                editableDetailsByUuid = editableDetails,
            )
        }

        private fun toSegmentRow(
            part: ScheduledMessagePartEntity,
            totalParts: Int,
        ): SegmentStatusRowUiModel {
            val partState =
                runCatching { ScheduledMessagePartState.valueOf(part.state) }
                    .getOrDefault(ScheduledMessagePartState.QUEUED)
            val detail =
                when (partState) {
                    ScheduledMessagePartState.SENT -> {
                        val at = part.completedAtEpochMillis?.let(::formatTimeOnly)
                        if (at != null) "Sent at $at" else "Sent"
                    }
                    ScheduledMessagePartState.FAILED -> {
                        val reason = part.failureReason?.takeIf { it.isNotBlank() } ?: "Carrier error"
                        "Failed ($reason)"
                    }
                    ScheduledMessagePartState.DISPATCHED_TO_RADIO -> "Dispatched to radio"
                    ScheduledMessagePartState.QUEUED -> "Queued"
                }
            return SegmentStatusRowUiModel(
                partNumber = part.partIndex + 1,
                totalParts = totalParts,
                state = partState,
                statusDetail = detail,
            )
        }

        private fun formatTimeOnly(epochMillis: Long): String =
            Instant
                .ofEpochMilli(epochMillis)
                .atZone(ZoneId.systemDefault())
                .format(timeFormatter)

        private fun formatDateTime(epochMillis: Long): String =
            Instant
                .ofEpochMilli(epochMillis)
                .atZone(ZoneId.systemDefault())
                .format(dateTimeFormatter)
    }
