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
import kotlinx.coroutines.flow.MutableStateFlow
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
        private val transientStatusMessage = MutableStateFlow<String?>(null)

        val uiState: StateFlow<SchedulerUiState> =
            combine(
                ledgerDao.observeAllWithParts(),
                coordinator.canScheduleExactAlarms,
                coordinator.armedDirectBootCount,
                transientStatusMessage,
            ) { allMessages, canExact, armedCount, statusMsg ->
                buildSchedulerUiState(
                    allMessages = allMessages,
                    canScheduleExactAlarms = canExact,
                    armedDirectBootCount = armedCount,
                    statusMessage = statusMsg,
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
                transientStatusMessage.value = "Scheduled SMS cancelled."
            }
        }

        @Suppress("LongParameterList")
        fun onEditScheduledMessage(
            scheduleUuid: String,
            scheduledForEpochMillis: Long,
            bodyText: String? = null,
            subId: Int? = null,
            updateSubId: Boolean = false,
            simLabel: String? = null,
            nowEpochMillis: Long = System.currentTimeMillis(),
        ) {
            if (scheduledForEpochMillis <= nowEpochMillis) {
                transientStatusMessage.value = "Choose a future date and time."
                return
            }
            viewModelScope.launch {
                val updated =
                    runCatching {
                        radioDispatcher.updateScheduledMessage(
                            scheduleUuid = scheduleUuid,
                            scheduledForEpochMillis = scheduledForEpochMillis,
                            bodyText = bodyText,
                            subId = subId,
                            updateSubId = updateSubId,
                            simLabel = simLabel,
                            nowEpochMillis = nowEpochMillis,
                        )
                    }.getOrNull()
                transientStatusMessage.value =
                    if (updated != null) {
                        "Updated scheduled SMS for ${formatSchedulerDateTime(scheduledForEpochMillis)}."
                    } else {
                        "Unable to update scheduled SMS."
                    }
            }
        }

        fun onUpdateScheduledMessage(
            scheduleUuid: String,
            bodyText: String,
            scheduledForEpochMillis: Long,
        ) {
            onEditScheduledMessage(
                scheduleUuid = scheduleUuid,
                scheduledForEpochMillis = scheduledForEpochMillis,
                bodyText = bodyText,
            )
        }

        fun onDismissStatusMessage() {
            transientStatusMessage.value = null
        }

        fun createRequestExactAlarmIntent(): Intent = exactAlarmCapability.createRequestExactAlarmIntent()

        @Suppress("LongMethod")
        private fun buildSchedulerUiState(
            allMessages: List<ScheduledMessageWithParts>,
            canScheduleExactAlarms: Boolean,
            armedDirectBootCount: Int,
            statusMessage: String?,
        ): SchedulerUiState {
            val needsAttention = mutableListOf<NeedsAttentionMessageCardUiModel>()
            val scheduled = mutableListOf<ScheduledQueueItemUiModel>()
            val sent = mutableListOf<ScheduledQueueItemUiModel>()
            val editableMeta = LinkedHashMap<String, EditableScheduledMessageMeta>()
            val editableDetails = LinkedHashMap<String, ScheduledMessageActionSheetTarget>()

            for (bundle in allMessages) {
                val state =
                    runCatching { ScheduledMessageState.valueOf(bundle.message.state) }
                        .getOrDefault(ScheduledMessageState.SCHEDULED)
                val orderedParts = bundle.orderedParts
                val totalParts = orderedParts.size.coerceAtLeast(1)
                val recipientTitle =
                    bundle.message.recipientDisplayName.ifBlank {
                        bundle.message.recipientAddress
                    }
                val sentPartCount =
                    orderedParts.count {
                        it.state == ScheduledMessagePartState.SENT.name
                    }
                val hasSentParts =
                    orderedParts.any { part ->
                        part.state == ScheduledMessagePartState.SENT.name ||
                            part.state == ScheduledMessagePartState.DISPATCHED_TO_RADIO.name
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
                        val formattedTime = formatSchedulerDateTime(bundle.message.scheduledForEpochMillis)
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
                        editableMeta[bundle.message.scheduleUuid] =
                            EditableScheduledMessageMeta(
                                scheduleUuid = bundle.message.scheduleUuid,
                                recipientTitle = recipientTitle,
                                bodyText = bundle.message.bodyText,
                                scheduledForEpochMillis = bundle.message.scheduledForEpochMillis,
                                simLabel = bundle.message.simLabel,
                                partCount = totalParts,
                                hasSentParts = hasSentParts,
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
                        val formattedTime = formatSchedulerDateTime(bundle.message.scheduledForEpochMillis)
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
                                isEditable = state == ScheduledMessageState.SCHEDULED,
                            )
                        if (state == ScheduledMessageState.SCHEDULED) {
                            editableMeta[bundle.message.scheduleUuid] =
                                EditableScheduledMessageMeta(
                                    scheduleUuid = bundle.message.scheduleUuid,
                                    recipientTitle = recipientTitle,
                                    bodyText = bundle.message.bodyText,
                                    scheduledForEpochMillis = bundle.message.scheduledForEpochMillis,
                                    simLabel = bundle.message.simLabel,
                                    partCount = totalParts,
                                    hasSentParts = hasSentParts,
                                )
                        }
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
                                    "${formatSchedulerDateTime(bundle.message.updatedAtEpochMillis)} · " +
                                        "Sent ($totalParts SMS ${if (totalParts == 1) "part" else "parts"})",
                                simBadgeLabel = bundle.message.simLabel,
                                isEditable = false,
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
                editableMetaByUuid = editableMeta,
                editableDetailsByUuid = editableDetails,
                statusMessage = statusMessage,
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
                        val at = part.completedAtEpochMillis?.let(::formatSchedulerTimeOnly)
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
    }

private val schedulerTimeFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("h:mm a", Locale.US)
private val schedulerDateTimeFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MMM d, h:mm a", Locale.US)

private fun formatSchedulerTimeOnly(epochMillis: Long): String =
    Instant
        .ofEpochMilli(epochMillis)
        .atZone(ZoneId.systemDefault())
        .format(schedulerTimeFormatter)

private fun formatSchedulerDateTime(epochMillis: Long): String =
    Instant
        .ofEpochMilli(epochMillis)
        .atZone(ZoneId.systemDefault())
        .format(schedulerDateTimeFormatter)
