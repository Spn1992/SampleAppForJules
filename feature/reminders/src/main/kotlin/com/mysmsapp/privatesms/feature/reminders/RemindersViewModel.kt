package com.mysmsapp.privatesms.feature.reminders

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.common.ScheduleTimeFormatter
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderWithSchedules
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.database.SmartReminderEntity
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageCardMapper
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageInput
import com.mysmsapp.privatesms.core.designsystem.component.ScheduledMessagePartStatusInput
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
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
                        canScheduleExactAlarms = coordinator.canScheduleExactAlarms.value,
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
                coordinator.markReminderCompleted(reminderId)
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
                            scheduleSummary = "${ScheduleTimeFormatter.formatDateTime(triggerTime)} · $modeSuffix",
                            hydratedFromDirectBoot = hydrated,
                        )
                    }

            val attentionSms =
                messages
                    .filter {
                        it.message.state == ScheduledMessageState.NEEDS_ATTENTION.name ||
                            it.message.state == ScheduledMessageState.FAILED.name
                    }.map { bundle ->
                        NeedsAttentionMessageCardMapper.map(
                            input =
                                NeedsAttentionMessageInput(
                                    scheduleUuid = bundle.message.scheduleUuid,
                                    recipientDisplayName = bundle.message.recipientDisplayName,
                                    recipientAddress = bundle.message.recipientAddress,
                                    simLabel = bundle.message.simLabel,
                                    scheduledForEpochMillis = bundle.message.scheduledForEpochMillis,
                                    isUnicode = SmsSegmentSplitter.isUnicodeUcs2(bundle.message.bodyText),
                                    parts =
                                        bundle.orderedParts.map { part ->
                                            ScheduledMessagePartStatusInput(
                                                partIndex = part.partIndex,
                                                stateName = part.state,
                                                completedAtEpochMillis = part.completedAtEpochMillis,
                                                failureReason = part.failureReason,
                                            )
                                        },
                                ),
                            formatDateTime = ScheduleTimeFormatter::formatDateTime,
                            formatTimeOnly = ScheduleTimeFormatter::formatTimeOnly,
                            fallbackOnBlankFailureReason = false,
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
    }
