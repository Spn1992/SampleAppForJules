package com.mysmsapp.privatesms.feature.reminders

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderWithSchedules
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.database.SmartReminderEntity
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageCardUiModel
import com.mysmsapp.privatesms.core.designsystem.component.SegmentStatusRowUiModel
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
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
class RemindersViewModel
    @Inject
    constructor(
        private val reminderDao: ReminderScheduleDao,
        private val ledgerDao: ScheduledMessageLedgerDao,
        private val passbookDao: PassbookDao,
        private val coordinator: DirectBootScheduleCoordinator,
        private val radioDispatcher: ScheduledSmsRadioDispatcher,
        private val exactAlarmCapability: ExactAlarmCapability,
    ) : ViewModel() {
        private val timeFormatter: DateTimeFormatter =
            DateTimeFormatter.ofPattern("h:mm a", Locale.US)
        private val dateTimeFormatter: DateTimeFormatter =
            DateTimeFormatter.ofPattern("MMM d, h:mm a", Locale.US)

        val uiState: StateFlow<RemindersUiState> =
            combine(
                reminderDao.observeAllRemindersWithSchedules(),
                ledgerDao.observeAllWithParts(),
                passbookDao.observeReminders(),
                coordinator.canScheduleExactAlarms,
                coordinator.armedDirectBootCount,
            ) { reminders, messages, autoPayEntities, canExact, armedCount ->
                buildUiState(
                    reminders = reminders,
                    messages = messages,
                    autoPayEntities = autoPayEntities,
                    canScheduleExactAlarms = canExact,
                    armedDirectBootCount = armedCount,
                )
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue =
                    RemindersUiState(
                        isLoading = true,
                        canScheduleExactAlarms = exactAlarmCapability.canScheduleExactAlarms(),
                    ),
            )

        fun onForegroundResume() {
            viewModelScope.launch {
                coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME)
            }
        }

        fun onCreateReminder(
            title: String,
            reminderType: ReminderType,
            triggerEpochMillis: Long,
            providerName: String? = null,
        ) {
            val trimmedTitle = title.trim()
            if (trimmedTitle.isEmpty()) return
            viewModelScope.launch {
                coordinator.scheduleReminder(
                    reminderType = reminderType,
                    title = trimmedTitle,
                    providerName = providerName?.trim()?.takeIf { it.isNotBlank() },
                    eventEpochMillis = triggerEpochMillis,
                    triggerEpochMillis = triggerEpochMillis,
                )
            }
        }

        fun onMarkReminderCompleted(reminderId: String) {
            viewModelScope.launch {
                reminderDao.updateReminderStatus(
                    reminderId = reminderId,
                    status = ReminderStatus.COMPLETED.name,
                    updatedAtEpochMillis = System.currentTimeMillis(),
                )
                coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME)
            }
        }

        fun onRetryFailedSmsParts(scheduleUuid: String) {
            viewModelScope.launch {
                radioDispatcher.retryFailedParts(scheduleUuid)
            }
        }

        fun createRequestExactAlarmIntent(): Intent = exactAlarmCapability.createRequestExactAlarmIntent()

        private fun buildUiState(
            reminders: List<ReminderWithSchedules>,
            messages: List<ScheduledMessageWithParts>,
            autoPayEntities: List<SmartReminderEntity>,
            canScheduleExactAlarms: Boolean,
            armedDirectBootCount: Int,
        ): RemindersUiState {
            val activeCards =
                reminders
                    .filter { it.reminder.status == ReminderStatus.ACTIVE.name }
                    .map { bundle ->
                        val type =
                            runCatching { ReminderType.valueOf(bundle.reminder.reminderType) }
                                .getOrDefault(ReminderType.CUSTOM)
                        val primarySchedule = bundle.schedules.minByOrNull { it.triggerEpochMillis }
                        val hydrated = bundle.schedules.any { it.firedInDirectBoot }
                        val triggerTime = primarySchedule?.triggerEpochMillis ?: bundle.reminder.eventEpochMillis
                        val modeSuffix =
                            when {
                                hydrated -> "Hydrated after Direct Boot alert"
                                !canScheduleExactAlarms || primarySchedule?.exactAlarmGranted == false ->
                                    "Approximate window (±10 min)"
                                else -> "Exact alarm"
                            }
                        val subtitleParts =
                            buildList {
                                bundle.reminder.providerName
                                    ?.takeIf { it.isNotBlank() }
                                    ?.let { add(it) }
                                bundle.reminder.referenceCode
                                    ?.takeIf { it.isNotBlank() }
                                    ?.let { add("Ref $it") }
                                bundle.reminder.amountPaise?.let { paise ->
                                    add("₹${paise / 100}")
                                }
                            }
                        ReminderCardUiModel(
                            reminderId = bundle.reminder.reminderId,
                            reminderType = type,
                            title = bundle.reminder.title,
                            subtitle =
                                if (subtitleParts.isEmpty()) {
                                    "Private local reminder"
                                } else {
                                    subtitleParts.joinToString(" · ")
                                },
                            scheduleSummary = "${formatDateTime(triggerTime)} · $modeSuffix",
                            hydratedFromDirectBoot = hydrated,
                        )
                    }

            val attentionSms =
                messages
                    .filter {
                        it.message.state == ScheduledMessageState.NEEDS_ATTENTION.name ||
                            it.message.state == ScheduledMessageState.FAILED.name
                    }.map { bundle ->
                        val orderedParts = bundle.orderedParts
                        val totalParts = orderedParts.size.coerceAtLeast(1)
                        val scriptTag =
                            if (SmsSegmentSplitter.isUnicodeUcs2(bundle.message.bodyText)) {
                                "Unicode"
                            } else {
                                "SMS"
                            }
                        NeedsAttentionMessageCardUiModel(
                            scheduleUuid = bundle.message.scheduleUuid,
                            recipientTitle =
                                bundle.message.recipientDisplayName.ifBlank {
                                    bundle.message.recipientAddress
                                },
                            simBadgeLabel = bundle.message.simLabel,
                            scheduleSubtitle = "${formatDateTime(
                                bundle.message.scheduledForEpochMillis,
                            )} · $scriptTag ($totalParts SMS ${if (totalParts == 1) "part" else "parts"})",
                            segments =
                                orderedParts.map { part ->
                                    val partState =
                                        runCatching { ScheduledMessagePartState.valueOf(part.state) }
                                            .getOrDefault(ScheduledMessagePartState.QUEUED)
                                    val detail =
                                        when (partState) {
                                            ScheduledMessagePartState.SENT -> {
                                                val at = part.completedAtEpochMillis?.let(::formatTimeOnly)
                                                if (at != null) "Sent at $at" else "Sent"
                                            }
                                            ScheduledMessagePartState.FAILED ->
                                                "Failed (${part.failureReason ?: "Carrier error"})"
                                            ScheduledMessagePartState.DISPATCHED_TO_RADIO -> "Dispatched to radio"
                                            ScheduledMessagePartState.QUEUED -> "Queued"
                                        }
                                    SegmentStatusRowUiModel(
                                        partNumber = part.partIndex + 1,
                                        totalParts = totalParts,
                                        state = partState,
                                        statusDetail = detail,
                                    )
                                },
                        )
                    }

            return RemindersUiState(
                isLoading = false,
                canScheduleExactAlarms = canScheduleExactAlarms,
                isDirectBootReady = true,
                armedDirectBootCount = armedDirectBootCount,
                autoPayNotices = autoPayEntities.map { it.toDomain() },
                activeReminders = activeCards,
                needsAttentionMessages = attentionSms,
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
