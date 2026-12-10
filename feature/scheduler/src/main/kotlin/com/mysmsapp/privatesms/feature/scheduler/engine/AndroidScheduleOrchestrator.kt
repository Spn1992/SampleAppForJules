package com.mysmsapp.privatesms.feature.scheduler.engine

import android.telephony.SmsManager
import com.mysmsapp.privatesms.core.database.AlarmOptInReminderEntity
import com.mysmsapp.privatesms.core.database.AlarmOptInReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ScheduleLedgerDao
import com.mysmsapp.privatesms.core.database.AlarmOptInScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.AlarmOptInScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.database.toDomainModel
import com.mysmsapp.privatesms.core.model.DeterministicPartRequestCode
import com.mysmsapp.privatesms.core.model.PostUnlockCatchUpReport
import com.mysmsapp.privatesms.core.model.ReminderRecordState
import com.mysmsapp.privatesms.core.model.ScheduleDeliveryTier
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.model.ScheduledReminderItem
import com.mysmsapp.privatesms.core.model.ScheduledSmsWithParts
import com.mysmsapp.privatesms.core.notifications.PostUnlockCatchUpNotifier
import com.mysmsapp.privatesms.domain.CreateReminderRequest
import com.mysmsapp.privatesms.domain.CreateScheduledSmsRequest
import com.mysmsapp.privatesms.domain.LifecycleReconcileTrigger
import com.mysmsapp.privatesms.domain.ScheduleOrchestrator
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Singleton
class AndroidScheduleOrchestrator @Inject constructor(
    private val ledgerDaoProvider: Provider<ScheduleLedgerDao>,
    private val userUnlockChecker: UserUnlockChecker,
    private val exactAlarmCapabilityChecker: ExactAlarmCapabilityChecker,
    private val alarmSchedulerGateway: AlarmSchedulerGateway,
    private val smsRadioGateway: SmsRadioGateway,
    private val catchUpNotifier: PostUnlockCatchUpNotifier,
) : ScheduleOrchestrator {

    private val reconcileMutex = Mutex()

    private val _canScheduleExactAlarms = MutableStateFlow(
        exactAlarmCapabilityChecker.canScheduleExactAlarms(),
    )
    override val canScheduleExactAlarms: StateFlow<Boolean> = _canScheduleExactAlarms.asStateFlow()

    private val _latestCatchUpReport = MutableStateFlow<PostUnlockCatchUpReport?>(null)
    override val latestCatchUpReport: StateFlow<PostUnlockCatchUpReport?> = _latestCatchUpReport.asStateFlow()

    private fun ledgerDao(): ScheduleLedgerDao = ledgerDaoProvider.get()

    override fun observeReminders(): Flow<List<ScheduledReminderItem>> {
        val dao = ledgerDao()
        return combine(
            dao.observeReminderEntities(),
            dao.observeReminderScheduleEntities(),
        ) { reminders, schedules ->
            val remindersById = reminders.associateBy { it.reminderId }
            schedules.mapNotNull { schedule ->
                remindersById[schedule.reminderId]?.toDomainModel(schedule)
            }
        }
    }

    override fun observeScheduledMessages(): Flow<List<ScheduledSmsWithParts>> {
        val dao = ledgerDao()
        return combine(
            dao.observeScheduledMessageEntities(),
            dao.observeScheduledMessagePartEntities(),
        ) { messages, allParts ->
            val partsByUuid = allParts.groupBy { it.scheduleUuid }
            messages.map { message ->
                message.toDomainModel(partsByUuid[message.scheduleUuid].orEmpty())
            }
        }
    }

    override suspend fun scheduleReminder(
        request: CreateReminderRequest,
        nowMillis: Long,
    ): ScheduledReminderItem {
        check(userUnlockChecker.isUserUnlocked()) {
            "Cannot write schedule records while credential-encrypted storage is locked."
        }
        val exactGranted = refreshExactAlarmCapability()
        // Guardrail: never enable setAlarmClock globally by default — strictly honors request.pinAsAlarmClock.
        val tier = ScheduleLedgerDao.computeDeliveryTier(
            pinAsAlarmClock = request.pinAsAlarmClock,
            exactAlarmGranted = exactGranted,
        )
        val reminderEntity = AlarmOptInReminderEntity(
            reminderId = request.reminderId,
            sourceSmsId = request.sourceSmsId,
            title = request.title,
            subtitle = request.subtitle,
            formattedTimeLabel = request.formattedTimeLabel,
            category = request.category.name,
            dueAtEpochMillis = request.triggerEpochMillis,
            amountPaise = request.amountPaise,
            pinAsAlarmClock = request.pinAsAlarmClock,
            state = ReminderRecordState.ACTIVE.name,
            createdAtEpochMillis = nowMillis,
            updatedAtEpochMillis = nowMillis,
        )
        val scheduleEntity = AlarmOptInReminderScheduleEntity(
            scheduleId = request.scheduleId,
            reminderId = request.reminderId,
            triggerEpochMillis = request.triggerEpochMillis,
            pinAsAlarmClock = request.pinAsAlarmClock,
            deliveryTier = tier.name,
            exactAlarmGranted = exactGranted,
            firedAtEpochMillis = null,
            caughtUpAtEpochMillis = null,
            snoozedUntilMillis = null,
            createdAtEpochMillis = nowMillis,
            updatedAtEpochMillis = nowMillis,
        )
        val saved = ledgerDao().insertReminderWithSchedule(reminderEntity, scheduleEntity)
        if (request.triggerEpochMillis > nowMillis) {
            alarmSchedulerGateway.registerReminderTrigger(
                scheduleId = request.scheduleId,
                triggerEpochMillis = request.triggerEpochMillis,
                tier = tier,
                nowMillis = nowMillis,
            )
        }
        return saved
    }

    override suspend fun setReminderAlarmClockPin(
        reminderId: String,
        pinAsAlarmClock: Boolean,
        nowMillis: Long,
    ): ScheduledReminderItem? {
        if (!userUnlockChecker.isUserUnlocked()) return null
        val exactGranted = refreshExactAlarmCapability()
        val updated = ledgerDao().updateReminderAlarmClockPin(
            reminderId = reminderId,
            pinAsAlarmClock = pinAsAlarmClock,
            exactAlarmGranted = exactGranted,
            nowMillis = nowMillis,
        ) ?: return null

        if (updated.firedAtEpochMillis == null && updated.triggerEpochMillis > nowMillis) {
            alarmSchedulerGateway.registerReminderTrigger(
                scheduleId = updated.scheduleId,
                triggerEpochMillis = updated.triggerEpochMillis,
                tier = updated.deliveryTier,
                nowMillis = nowMillis,
            )
        }
        return updated
    }

    override suspend fun scheduleSms(
        request: CreateScheduledSmsRequest,
        nowMillis: Long,
    ): ScheduledSmsWithParts {
        check(userUnlockChecker.isUserUnlocked()) {
            "Cannot write scheduled SMS records while credential-encrypted storage is locked."
        }
        val exactGranted = refreshExactAlarmCapability()
        val tier = ScheduleLedgerDao.computeDeliveryTier(
            pinAsAlarmClock = request.pinAsAlarmClock,
            exactAlarmGranted = exactGranted,
        )
        val segments = smsRadioGateway.divideMessage(request.bodyText, request.subId)
        val totalParts = segments.size
        val messageEntity = AlarmOptInScheduledMessageEntity(
            scheduleUuid = request.scheduleUuid,
            conversationId = request.conversationId,
            recipientAddress = request.recipientAddress,
            recipientDisplayName = request.recipientDisplayName,
            simLabel = request.simLabel,
            subId = request.subId,
            bodyText = request.bodyText,
            scheduledForEpochMillis = request.scheduledForEpochMillis,
            formattedScheduledTime = request.formattedScheduledTime,
            pinAsAlarmClock = request.pinAsAlarmClock,
            deliveryTier = tier.name,
            state = ScheduledMessageState.SCHEDULED.name,
            needsAttentionReason = null,
            attemptCount = 0,
            createdAtEpochMillis = nowMillis,
            updatedAtEpochMillis = nowMillis,
        )
        val partEntities = segments.mapIndexed { index, segmentText ->
            AlarmOptInScheduledMessagePartEntity(
                scheduleUuid = request.scheduleUuid,
                partIndex = index,
                totalParts = totalParts,
                segmentText = segmentText,
                pendingIntentRequestCode = DeterministicPartRequestCode.forSegment(
                    scheduleUuid = request.scheduleUuid,
                    partIndex = index,
                ),
                state = ScheduledMessagePartState.QUEUED.name,
                lastRadioResultCode = null,
                attemptCount = 0,
                dispatchedAtEpochMillis = null,
                completedAtEpochMillis = null,
                createdAtEpochMillis = nowMillis,
                updatedAtEpochMillis = nowMillis,
            )
        }
        val saved = ledgerDao().insertScheduledMessageWithParts(messageEntity, partEntities)
        if (request.scheduledForEpochMillis > nowMillis) {
            alarmSchedulerGateway.registerScheduledSmsTrigger(
                scheduleUuid = request.scheduleUuid,
                triggerEpochMillis = request.scheduledForEpochMillis,
                tier = tier,
                nowMillis = nowMillis,
            )
        }
        return saved
    }

    override suspend fun cancelScheduledSms(scheduleUuid: String, nowMillis: Long) {
        if (!userUnlockChecker.isUserUnlocked()) return
        alarmSchedulerGateway.cancelScheduledSmsTrigger(scheduleUuid)
        ledgerDao().deleteScheduledMessage(scheduleUuid)
        refreshCatchUpReportAfterMutation(nowMillis)
    }

    override suspend fun reconcileAlarms(
        trigger: LifecycleReconcileTrigger,
        nowMillis: Long,
    ) = reconcileMutex.withLock {
        val exactGranted = refreshExactAlarmCapability()
        if (!userUnlockChecker.isUserUnlocked()) return@withLock

        val (reconciledReminders, reconciledMessages) = ledgerDao().reconcileDeliveryTiers(
            exactAlarmGranted = exactGranted,
            nowMillis = nowMillis,
        )

        for (schedule in reconciledReminders) {
            alarmSchedulerGateway.registerReminderTrigger(
                scheduleId = schedule.scheduleId,
                triggerEpochMillis = schedule.triggerEpochMillis,
                tier = ScheduleDeliveryTier.valueOf(schedule.deliveryTier),
                nowMillis = nowMillis,
            )
        }

        for (message in reconciledMessages) {
            alarmSchedulerGateway.registerScheduledSmsTrigger(
                scheduleUuid = message.scheduleUuid,
                triggerEpochMillis = message.scheduledForEpochMillis,
                tier = ScheduleDeliveryTier.valueOf(message.deliveryTier),
                nowMillis = nowMillis,
            )
        }
    }

    override suspend fun runPostUnlockCatchUpScan(
        trigger: LifecycleReconcileTrigger,
        nowMillis: Long,
    ): PostUnlockCatchUpReport = reconcileMutex.withLock {
        val exactGranted = refreshExactAlarmCapability()
        if (!userUnlockChecker.isUserUnlocked()) {
            return@withLock PostUnlockCatchUpReport(
                scannedAtEpochMillis = nowMillis,
                overdueReminders = emptyList(),
                pausedScheduledMessages = emptyList(),
                notificationPosted = false,
            )
        }

        val deviceRebooted = trigger == LifecycleReconcileTrigger.BOOT_COMPLETED ||
            trigger == LifecycleReconcileTrigger.USER_UNLOCKED

        val scanResult = ledgerDao().runPostUnlockCatchUpTransaction(
            nowMillis = nowMillis,
            deviceRebooted = deviceRebooted,
        )

        // Cancel pending OS alarms for any scheduled SMS transitioned to NEEDS_ATTENTION.
        for (paused in scanResult.pausedScheduledMessages) {
            alarmSchedulerGateway.cancelScheduledSmsTrigger(paused.scheduleUuid)
        }

        // Reconcile all remaining future schedules against current exact-alarm permission state.
        val (reconciledReminders, reconciledMessages) = ledgerDao().reconcileDeliveryTiers(
            exactAlarmGranted = exactGranted,
            nowMillis = nowMillis,
        )
        for (schedule in reconciledReminders) {
            alarmSchedulerGateway.registerReminderTrigger(
                scheduleId = schedule.scheduleId,
                triggerEpochMillis = schedule.triggerEpochMillis,
                tier = ScheduleDeliveryTier.valueOf(schedule.deliveryTier),
                nowMillis = nowMillis,
            )
        }
        for (message in reconciledMessages) {
            alarmSchedulerGateway.registerScheduledSmsTrigger(
                scheduleUuid = message.scheduleUuid,
                triggerEpochMillis = message.scheduledForEpochMillis,
                tier = ScheduleDeliveryTier.valueOf(message.deliveryTier),
                nowMillis = nowMillis,
            )
        }

        // Deduplicate notifications between consecutive USER_UNLOCKED and BOOT_COMPLETED broadcasts:
        // Only post when new overdue reminders were caught up, or when paused messages have not yet
        // been surfaced in the current session report.
        val previousPausedUuids = _latestCatchUpReport.value
            ?.pausedScheduledMessages
            ?.map { it.scheduleUuid }
            ?.toSet()
            .orEmpty()
        val hasNewlySurfacedPausedMessages = scanResult.pausedScheduledMessages.any {
            it.scheduleUuid !in previousPausedUuids
        }

        val shouldPostNotification = scanResult.newlyCaughtUpReminders.isNotEmpty() ||
            hasNewlySurfacedPausedMessages

        val notificationPosted = if (shouldPostNotification) {
            catchUpNotifier.postCatchUpSummary(
                overdueReminders = scanResult.newlyCaughtUpReminders,
                pausedScheduledMessages = scanResult.pausedScheduledMessages,
            )
        } else {
            false
        }

        val mergedOverdueReminders = (
            _latestCatchUpReport.value?.overdueReminders.orEmpty() +
                scanResult.newlyCaughtUpReminders
            ).distinctBy { it.scheduleId }

        val report = PostUnlockCatchUpReport(
            scannedAtEpochMillis = nowMillis,
            overdueReminders = mergedOverdueReminders,
            pausedScheduledMessages = scanResult.pausedScheduledMessages,
            notificationPosted = notificationPosted || (_latestCatchUpReport.value?.notificationPosted == true),
        )
        if (report.hasItemsRequiringReview) {
            _latestCatchUpReport.value = report
        }
        report
    }

    suspend fun fireDueReminder(
        scheduleId: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): ScheduledReminderItem? {
        if (!userUnlockChecker.isUserUnlocked()) return null
        val scheduleBefore = ledgerDao().getReminderScheduleById(scheduleId) ?: return null
        if (scheduleBefore.firedAtEpochMillis != null) return null
        val fired = ledgerDao().markReminderScheduleFired(scheduleId, nowMillis) ?: return null
        alarmSchedulerGateway.cancelReminderTrigger(scheduleId)
        catchUpNotifier.postDueReminderAlert(fired)
        return fired
    }

    override suspend fun dispatchDueScheduledSms(
        scheduleUuid: String,
        nowMillis: Long,
    ): ScheduledSmsWithParts? {
        if (!userUnlockChecker.isUserUnlocked()) return null
        alarmSchedulerGateway.cancelScheduledSmsTrigger(scheduleUuid)
        return executePreparedDispatch(
            scheduleUuid = scheduleUuid,
            nowMillis = nowMillis,
            retryOnly = false,
        )
    }

    override suspend fun confirmRetryUnsentSegments(
        scheduleUuid: String,
        nowMillis: Long,
    ): ScheduledSmsWithParts? {
        if (!userUnlockChecker.isUserUnlocked()) return null
        val result = executePreparedDispatch(
            scheduleUuid = scheduleUuid,
            nowMillis = nowMillis,
            retryOnly = true,
        )
        refreshCatchUpReportAfterMutation(nowMillis)
        return result
    }

    override suspend fun onSegmentRadioCompletion(
        scheduleUuid: String,
        partIndex: Int,
        requestCode: Int,
        radioSucceeded: Boolean,
        radioResultCode: Int,
        nowMillis: Long,
    ): ScheduledMessageState? {
        if (!userUnlockChecker.isUserUnlocked()) return null
        val nextState = ledgerDao().recordSegmentRadioResult(
            scheduleUuid = scheduleUuid,
            partIndex = partIndex,
            requestCode = requestCode,
            radioSucceeded = radioSucceeded,
            radioResultCode = radioResultCode,
            nowMillis = nowMillis,
        )
        if (nextState == ScheduledMessageState.SENT || nextState == ScheduledMessageState.NEEDS_ATTENTION) {
            refreshCatchUpReportAfterMutation(nowMillis)
        }
        return nextState
    }

    override fun dismissCatchUpSheet() {
        _latestCatchUpReport.value = null
    }

    private suspend fun executePreparedDispatch(
        scheduleUuid: String,
        nowMillis: Long,
        retryOnly: Boolean,
    ): ScheduledSmsWithParts? {
        val dao = ledgerDao()
        val plan = dao.prepareSegmentsForRadioDispatch(
            scheduleUuid = scheduleUuid,
            nowMillis = nowMillis,
            retryOnly = retryOnly,
        ) ?: return dao.getScheduledMessageById(scheduleUuid)?.let { existing ->
            existing.toDomainModel(dao.getPartsForMessage(scheduleUuid))
        }

        try {
            smsRadioGateway.dispatchSegments(
                subId = plan.parent.subId,
                recipientAddress = plan.parent.recipientAddress,
                totalParts = plan.allPartsAfterPersist.size,
                partsToDispatch = plan.partsToDispatch,
            )
        } catch (_: Throwable) {
            // Immediate synchronous failure before radio callback (e.g., missing SEND_SMS or airplane error):
            // mark ONLY the newly-dispatched segments FAILED while keeping SENT segments untouched.
            for (dispatchedPart in plan.partsToDispatch) {
                dao.recordSegmentRadioResult(
                    scheduleUuid = scheduleUuid,
                    partIndex = dispatchedPart.partIndex,
                    requestCode = dispatchedPart.pendingIntentRequestCode,
                    radioSucceeded = false,
                    radioResultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                    nowMillis = nowMillis,
                )
            }
        }

        val latestParent = dao.getScheduledMessageById(scheduleUuid) ?: return null
        val latestParts = dao.getPartsForMessage(scheduleUuid)
        return latestParent.toDomainModel(latestParts)
    }

    private suspend fun refreshCatchUpReportAfterMutation(nowMillis: Long) {
        val current = _latestCatchUpReport.value ?: return
        val dao = ledgerDao()
        val remainingPaused = current.pausedScheduledMessages.mapNotNull { item ->
            val fresh = dao.getScheduledMessageById(item.scheduleUuid) ?: return@mapNotNull null
            if (fresh.state == ScheduledMessageState.NEEDS_ATTENTION.name) {
                fresh.toDomainModel(dao.getPartsForMessage(item.scheduleUuid))
            } else {
                null
            }
        }
        val updated = current.copy(
            scannedAtEpochMillis = nowMillis,
            pausedScheduledMessages = remainingPaused,
        )
        _latestCatchUpReport.value = if (updated.hasItemsRequiringReview) updated else null
    }

    private fun refreshExactAlarmCapability(): Boolean {
        val granted = exactAlarmCapabilityChecker.canScheduleExactAlarms()
        _canScheduleExactAlarms.value = granted
        return granted
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SchedulerEngineModule {
    @Binds
    @Singleton
    abstract fun bindUserUnlockChecker(impl: AndroidUserUnlockChecker): UserUnlockChecker

    @Binds
    @Singleton
    abstract fun bindExactAlarmCapabilityChecker(
        impl: AndroidExactAlarmCapabilityChecker,
    ): ExactAlarmCapabilityChecker

    @Binds
    @Singleton
    abstract fun bindAlarmSchedulerGateway(
        impl: AndroidAlarmSchedulerGateway,
    ): AlarmSchedulerGateway

    @Binds
    @Singleton
    abstract fun bindSmsRadioGateway(impl: AndroidSmsRadioGateway): SmsRadioGateway

    @Binds
    @Singleton
    abstract fun bindScheduleOrchestrator(
        impl: AndroidScheduleOrchestrator,
    ): ScheduleOrchestrator
}
