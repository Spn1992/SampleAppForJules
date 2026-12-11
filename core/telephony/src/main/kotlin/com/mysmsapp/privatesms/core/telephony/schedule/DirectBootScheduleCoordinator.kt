package com.mysmsapp.privatesms.core.telephony.schedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.telephony.SmsManager
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.DirectBootTriggerEntry
import com.mysmsapp.privatesms.core.model.ExactAlarmDeliveryMode
import com.mysmsapp.privatesms.core.model.PendingIntentRequestCodes
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import dagger.Binds
import dagger.Module
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ReconcileReason {
    APP_STARTUP,
    FOREGROUND_RESUME,
    LOCKED_BOOT_COMPLETED,
    BOOT_COMPLETED,
    USER_UNLOCKED,
    PACKAGE_REPLACED,
    TIME_OR_TIMEZONE_CHANGED,
    EXACT_ALARM_PERMISSION_CHANGED,
    WORK_MANAGER_FALLBACK,
    BACKUP_RESTORED,
}

interface FallbackWorkScheduler {
    fun scheduleInexactFallbackWork(uniqueKey: String, delayMillis: Long)
    fun cancelInexactFallbackWork(uniqueKey: String)
}

@Singleton
class WorkManagerFallbackWorkScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
) : FallbackWorkScheduler {

    override fun scheduleInexactFallbackWork(uniqueKey: String, delayMillis: Long) {
        runCatching {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                .build()
            val request = OneTimeWorkRequestBuilder<ScheduleFallbackWorker>()
                .setInitialDelay(delayMillis.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
                .setConstraints(constraints)
                .addTag(FALLBACK_WORK_TAG)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "$FALLBACK_WORK_PREFIX$uniqueKey",
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }
    }

    override fun cancelInexactFallbackWork(uniqueKey: String) {
        runCatching {
            WorkManager.getInstance(context).cancelUniqueWork("$FALLBACK_WORK_PREFIX$uniqueKey")
        }
    }

    companion object {
        const val FALLBACK_WORK_PREFIX = "privatesms_schedule_fallback_"
        const val FALLBACK_WORK_TAG = "privatesms_schedule_fallback"
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class FallbackWorkSchedulerModule {
    @Binds
    @Singleton
    abstract fun bindFallbackWorkScheduler(
        impl: WorkManagerFallbackWorkScheduler,
    ): FallbackWorkScheduler
}

class ScheduleFallbackWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface WorkerEntryPoint {
        fun coordinator(): DirectBootScheduleCoordinator
    }

    override suspend fun doWork(): Result {
        val entryPoint = EntryPointAccessors.fromApplication(
            applicationContext,
            WorkerEntryPoint::class.java,
        )
        entryPoint.coordinator().reconcileAll(ReconcileReason.WORK_MANAGER_FALLBACK)
        return Result.success()
    }
}

object AlarmTriggerIntentFactory {
    const val ACTION_ALARM_TRIGGER = "com.mysmsapp.privatesms.action.SCHEDULE_ALARM_TRIGGER"
    const val EXTRA_ITEM_TYPE = "extra_item_type"
    const val EXTRA_SCHEDULE_UUID = "extra_schedule_uuid"

    fun createAlarmPendingIntent(
        context: Context,
        itemType: DirectBootItemType,
        scheduleUuid: String,
    ): PendingIntent {
        val canonicalUuid = UUID.fromString(scheduleUuid).toString().lowercase()
        val requestCode = PendingIntentRequestCodes.forAlarmTrigger(itemType, canonicalUuid)
        val intent = createExplicitIntent(context, itemType, canonicalUuid)
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun createExplicitIntent(
        context: Context,
        itemType: DirectBootItemType,
        scheduleUuid: String,
    ): Intent {
        val canonicalUuid = UUID.fromString(scheduleUuid).toString().lowercase()
        return Intent(context, ScheduleTriggerReceiver::class.java).apply {
            action = ACTION_ALARM_TRIGGER
            data = Uri.parse("privatesms://alarm/${itemType.name.lowercase()}/$canonicalUuid")
            putExtra(EXTRA_ITEM_TYPE, itemType.name)
            putExtra(EXTRA_SCHEDULE_UUID, canonicalUuid)
        }
    }
}

/**
 * Coordinates Direct Boot trigger persistence, `AlarmManager.canScheduleExactAlarms()`
 * reconciliation (`setExactAndAllowWhileIdle` vs `setAndAllowWhileIdle` + `WorkManager`),
 * redacted pre-unlock notifications, and `ACTION_USER_UNLOCKED` hydration.
 *
 * Security invariant:
 * Credential-encrypted DAOs and [ScheduledSmsRadioDispatcher] are injected via lazy [Provider]s
 * and are **never** dereferenced when `!userUnlockedChecker.isUserUnlocked()`.
 */
@Singleton
class DirectBootScheduleCoordinator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val directBootIndexStore: DirectBootTriggerIndexStore,
    private val notificationHelper: ScheduleNotificationHelper,
    private val exactAlarmCapability: ExactAlarmCapability,
    private val userUnlockedChecker: UserUnlockedChecker,
    private val fallbackWorkScheduler: FallbackWorkScheduler,
    private val reminderDaoProvider: Provider<ReminderScheduleDao>,
    private val ledgerDaoProvider: Provider<ScheduledMessageLedgerDao>,
    private val radioDispatcherProvider: Provider<ScheduledSmsRadioDispatcher>,
) {
    private val _canScheduleExactAlarms = MutableStateFlow(
        exactAlarmCapability.canScheduleExactAlarms(),
    )
    val canScheduleExactAlarms: StateFlow<Boolean> = _canScheduleExactAlarms.asStateFlow()

    private val _deliveryMode = MutableStateFlow(
        if (_canScheduleExactAlarms.value) {
            ExactAlarmDeliveryMode.EXACT
        } else {
            ExactAlarmDeliveryMode.INEXACT_FALLBACK
        },
    )
    val deliveryMode: StateFlow<ExactAlarmDeliveryMode> = _deliveryMode.asStateFlow()

    private val _armedDirectBootCount = MutableStateFlow(0)
    val armedDirectBootCount: StateFlow<Int> = _armedDirectBootCount.asStateFlow()

    fun refreshExactAlarmCapabilityState(): Boolean {
        val exactAllowed = exactAlarmCapability.canScheduleExactAlarms()
        _canScheduleExactAlarms.value = exactAllowed
        _deliveryMode.value = if (exactAllowed) {
            ExactAlarmDeliveryMode.EXACT
        } else {
            ExactAlarmDeliveryMode.INEXACT_FALLBACK
        }
        return exactAllowed
    }

    /**
     * Schedules a reminder in credential-encrypted Room storage, mirrors only its UUID,
     * trigger timestamp, and [DirectBootItemType] into the Tink-encrypted Direct Boot index,
     * and arms its alarm (or inexact fallback + WorkManager).
     */
    suspend fun scheduleReminder(
        reminderId: String = UUID.randomUUID().toString(),
        scheduleId: String = UUID.randomUUID().toString(),
        reminderType: ReminderType,
        title: String,
        providerName: String? = null,
        eventEpochMillis: Long,
        triggerEpochMillis: Long,
        amountPaise: Long? = null,
        referenceCode: String? = null,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        check(userUnlockedChecker.isUserUnlocked()) {
            "Cannot write full reminder metadata before user unlock."
        }
        val canonicalReminderId = UUID.fromString(reminderId).toString().lowercase()
        val canonicalScheduleId = UUID.fromString(scheduleId).toString().lowercase()
        val exactAllowed = refreshExactAlarmCapabilityState()

        val reminder = ReminderEntity(
            reminderId = canonicalReminderId,
            reminderType = reminderType.name,
            title = title,
            providerName = providerName,
            eventEpochMillis = eventEpochMillis,
            amountPaise = amountPaise,
            referenceCode = referenceCode,
            status = ReminderStatus.ACTIVE.name,
            createdAtEpochMillis = nowEpochMillis,
            updatedAtEpochMillis = nowEpochMillis,
        )
        val schedule = ReminderScheduleEntity(
            scheduleId = canonicalScheduleId,
            reminderId = canonicalReminderId,
            triggerEpochMillis = triggerEpochMillis,
            exactAlarmGranted = exactAllowed,
            createdAtEpochMillis = nowEpochMillis,
            updatedAtEpochMillis = nowEpochMillis,
        )

        reminderDaoProvider.get().upsertReminderWithSchedule(reminder, schedule)
        val entry = DirectBootTriggerEntry(
            scheduleUuid = canonicalScheduleId,
            triggerEpochMillis = triggerEpochMillis,
            itemType = reminderType.toDirectBootItemType(),
        )
        directBootIndexStore.upsertEntry(entry, nowEpochMillis)
        armSingleTrigger(
            entry = entry,
            exactAllowed = exactAllowed,
            isUnlocked = true,
            nowEpochMillis = nowEpochMillis,
        )
        _armedDirectBootCount.value = runCatching { directBootIndexStore.readEntries().size }.getOrDefault(0)
    }

    /**
     * Arms `AlarmManager` (and `FallbackWorkScheduler` when exact alarms are unavailable) for a
     * scheduled SMS trigger immediately after persisting it in Room and the Direct Boot index.
     */
    fun armScheduledSmsTrigger(
        scheduleUuid: String,
        triggerEpochMillis: Long,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        val canonicalUuid = UUID.fromString(scheduleUuid).toString().lowercase()
        val exactAllowed = refreshExactAlarmCapabilityState()
        val entry = DirectBootTriggerEntry(
            scheduleUuid = canonicalUuid,
            triggerEpochMillis = triggerEpochMillis,
            itemType = DirectBootItemType.SCHEDULED_SMS,
        )
        armSingleTrigger(
            entry = entry,
            exactAllowed = exactAllowed,
            isUnlocked = userUnlockedChecker.isUserUnlocked(),
            nowEpochMillis = nowEpochMillis,
        )
        _armedDirectBootCount.value = runCatching { directBootIndexStore.readEntries().size }.getOrDefault(0)
        return exactAllowed
    }

    /**
     * Cancels both `AlarmManager` and `FallbackWorkScheduler` entries for a scheduled SMS.
     */
    fun cancelScheduledSmsTrigger(scheduleUuid: String) {
        val canonicalUuid = runCatching {
            UUID.fromString(scheduleUuid).toString().lowercase()
        }.getOrNull() ?: return
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val pendingIntent = AlarmTriggerIntentFactory.createAlarmPendingIntent(
            context = context,
            itemType = DirectBootItemType.SCHEDULED_SMS,
            scheduleUuid = canonicalUuid,
        )
        runCatching { alarmManager?.cancel(pendingIntent) }
        runCatching { pendingIntent.cancel() }
        fallbackWorkScheduler.cancelInexactFallbackWork(
            "${DirectBootItemType.SCHEDULED_SMS.name}:$canonicalUuid",
        )
        _armedDirectBootCount.value = runCatching { directBootIndexStore.readEntries().size }.getOrDefault(0)
    }

    /**
     * Snoozes a fired or pending reminder schedule by [snoozeDurationMillis] and re-arms its
     * alarm and Direct Boot index entry.
     */
    suspend fun snoozeReminder(
        scheduleId: String,
        snoozeDurationMillis: Long = DEFAULT_REMINDER_SNOOZE_MILLIS,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        if (!userUnlockedChecker.isUserUnlocked()) return false
        val canonicalScheduleId = runCatching {
            UUID.fromString(scheduleId).toString().lowercase()
        }.getOrNull() ?: return false

        val reminderDao = reminderDaoProvider.get()
        val schedule = reminderDao.getScheduleById(canonicalScheduleId) ?: return false
        val reminder = reminderDao.getReminderWithSchedules(schedule.reminderId)?.reminder ?: return false
        val reminderType = runCatching { ReminderType.valueOf(reminder.reminderType) }
            .getOrDefault(ReminderType.CUSTOM)
        val exactAllowed = refreshExactAlarmCapabilityState()
        val snoozedUntil = nowEpochMillis + snoozeDurationMillis.coerceAtLeast(60_000L)

        reminderDao.upsertSchedule(
            schedule.copy(
                triggerEpochMillis = snoozedUntil,
                exactAlarmGranted = exactAllowed,
                firedAtEpochMillis = null,
                firedInDirectBoot = false,
                snoozedUntilMillis = snoozedUntil,
                updatedAtEpochMillis = nowEpochMillis,
            ),
        )
        val entry = DirectBootTriggerEntry(
            scheduleUuid = canonicalScheduleId,
            triggerEpochMillis = snoozedUntil,
            itemType = reminderType.toDirectBootItemType(),
        )
        directBootIndexStore.upsertEntry(entry, nowEpochMillis)
        armSingleTrigger(
            entry = entry,
            exactAllowed = exactAllowed,
            isUnlocked = true,
            nowEpochMillis = nowEpochMillis,
        )
        _armedDirectBootCount.value = runCatching { directBootIndexStore.readEntries().size }.getOrDefault(0)
        return true
    }

    /**
     * Marks the reminder owning [scheduleId] as [ReminderStatus.COMPLETED], cancels its pending
     * alarm and WorkManager fallback, and removes it from the Direct Boot trigger index.
     */
    suspend fun markReminderDone(
        scheduleId: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        if (!userUnlockedChecker.isUserUnlocked()) return false
        val canonicalScheduleId = runCatching {
            UUID.fromString(scheduleId).toString().lowercase()
        }.getOrNull() ?: return false

        val reminderDao = reminderDaoProvider.get()
        val schedule = reminderDao.getScheduleById(canonicalScheduleId) ?: return false
        val reminder = reminderDao.getReminderWithSchedules(schedule.reminderId)?.reminder ?: return false
        val reminderType = runCatching { ReminderType.valueOf(reminder.reminderType) }
            .getOrDefault(ReminderType.CUSTOM)
        val itemType = reminderType.toDirectBootItemType()

        reminderDao.updateReminderStatus(
            reminderId = reminder.reminderId,
            status = ReminderStatus.COMPLETED.name,
            updatedAtEpochMillis = nowEpochMillis,
        )
        directBootIndexStore.removeEntry(itemType, canonicalScheduleId, nowEpochMillis)

        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val pendingIntent = AlarmTriggerIntentFactory.createAlarmPendingIntent(
            context = context,
            itemType = itemType,
            scheduleUuid = canonicalScheduleId,
        )
        runCatching { alarmManager?.cancel(pendingIntent) }
        runCatching { pendingIntent.cancel() }
        fallbackWorkScheduler.cancelInexactFallbackWork("${itemType.name}:$canonicalScheduleId")
        _armedDirectBootCount.value = runCatching { directBootIndexStore.readEntries().size }.getOrDefault(0)
        return true
    }

    /**
     * Reconciles exact-alarm permission state, Direct Boot triggers, pre-unlock notifications,
     * post-unlock card hydration, and due/stuck scheduled SMS messages.
     */
    suspend fun reconcileAll(
        reason: ReconcileReason,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        val exactAllowed = refreshExactAlarmCapabilityState()
        if (!userUnlockedChecker.isUserUnlocked()) {
            reconcileLockedDirectBoot(
                exactAllowed = exactAllowed,
                nowEpochMillis = nowEpochMillis,
            )
            return
        }

        reconcileUnlocked(
            reason = reason,
            exactAllowed = exactAllowed,
            nowEpochMillis = nowEpochMillis,
        )
    }

    /**
     * Handles an OS alarm broadcast for `(itemType, scheduleUuid)` in either Direct Boot
     * (locked) or normal unlocked mode.
     */
    suspend fun onAlarmTriggered(
        itemType: DirectBootItemType,
        scheduleUuid: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        val canonicalUuid = runCatching {
            UUID.fromString(scheduleUuid).toString().lowercase()
        }.getOrNull() ?: return

        if (!userUnlockedChecker.isUserUnlocked()) {
            val entries = runCatching { directBootIndexStore.readEntries() }.getOrElse { emptyList() }
            val matched = entries.firstOrNull {
                it.itemType == itemType && it.scheduleUuid.equals(canonicalUuid, ignoreCase = true)
            } ?: DirectBootTriggerEntry(
                scheduleUuid = canonicalUuid,
                triggerEpochMillis = nowEpochMillis,
                itemType = itemType,
            )
            if (!matched.firedWhileLocked) {
                notificationHelper.postPreUnlockRedactedAlert(matched)
                directBootIndexStore.markFiredWhileLocked(
                    itemType = itemType,
                    scheduleUuid = canonicalUuid,
                    nowEpochMillis = nowEpochMillis,
                )
            }
            return
        }

        // Unlocked path: hydrate full reminder notification or dispatch scheduled SMS
        fallbackWorkScheduler.cancelInexactFallbackWork("${itemType.name}:$canonicalUuid")
        when (itemType) {
            DirectBootItemType.TRAVEL_REMINDER,
            DirectBootItemType.BILL_REMINDER,
            DirectBootItemType.CUSTOM_REMINDER,
            -> {
                fireAndHydrateUnlockedReminder(
                    scheduleId = canonicalUuid,
                    firedInDirectBoot = false,
                    nowEpochMillis = nowEpochMillis,
                )
                directBootIndexStore.removeEntry(itemType, canonicalUuid, nowEpochMillis)
            }

            DirectBootItemType.SCHEDULED_SMS -> {
                radioDispatcherProvider.get().dispatchDueMessage(
                    scheduleUuid = canonicalUuid,
                    nowEpochMillis = nowEpochMillis,
                )
            }
        }
        _armedDirectBootCount.value = runCatching { directBootIndexStore.readEntries().size }.getOrDefault(0)
    }

    private fun reconcileLockedDirectBoot(
        exactAllowed: Boolean,
        nowEpochMillis: Long,
    ) {
        val entries = runCatching { directBootIndexStore.readEntries() }.getOrElse { emptyList() }
        _armedDirectBootCount.value = entries.size
        for (entry in entries) {
            if (entry.firedWhileLocked) continue
            if (entry.triggerEpochMillis <= nowEpochMillis) {
                notificationHelper.postPreUnlockRedactedAlert(entry)
                directBootIndexStore.markFiredWhileLocked(
                    itemType = entry.itemType,
                    scheduleUuid = entry.scheduleUuid,
                    nowEpochMillis = nowEpochMillis,
                )
            } else {
                armAlarmManagerOnly(entry, exactAllowed)
            }
        }
    }

    private suspend fun reconcileUnlocked(
        reason: ReconcileReason,
        exactAllowed: Boolean,
        nowEpochMillis: Long,
    ) {
        val reminderDao = reminderDaoProvider.get()
        val ledgerDao = ledgerDaoProvider.get()
        val radioDispatcher = radioDispatcherProvider.get()

        reminderDao.updatePendingExactAlarmFlag(
            exactAlarmGranted = exactAllowed,
            updatedAtEpochMillis = nowEpochMillis,
        )
        ledgerDao.updatePendingExactAlarmFlag(
            exactAlarmGranted = exactAllowed,
            updatedAtEpochMillis = nowEpochMillis,
        )

        reconcileInFlightRadioMessages(
            ledgerDao = ledgerDao,
            reason = reason,
            nowEpochMillis = nowEpochMillis,
        )

        val lockedEntriesByKey = runCatching { directBootIndexStore.readEntries() }
            .getOrElse { emptyList() }
            .associateBy { "${it.itemType.name}:${it.scheduleUuid.lowercase()}" }

        val activeDirectBootEntries = mutableListOf<DirectBootTriggerEntry>()

        // 1. Reconcile active reminder schedules & hydrate any Direct Boot alerts
        val pendingSchedules = reminderDao.getPendingActiveSchedules()
        for (schedule in pendingSchedules) {
            val parent = reminderDao.getReminderWithSchedules(schedule.reminderId)?.reminder ?: continue
            val reminderType = runCatching { ReminderType.valueOf(parent.reminderType) }
                .getOrDefault(ReminderType.CUSTOM)
            val itemType = reminderType.toDirectBootItemType()
            val canonicalId = schedule.scheduleId.lowercase()
            val lockedEntry = lockedEntriesByKey["${itemType.name}:$canonicalId"]
            val effectiveTrigger = schedule.snoozedUntilMillis ?: schedule.triggerEpochMillis

            if (lockedEntry?.firedWhileLocked == true || effectiveTrigger <= nowEpochMillis) {
                fireAndHydrateUnlockedReminder(
                    scheduleId = schedule.scheduleId,
                    firedInDirectBoot = lockedEntry?.firedWhileLocked == true,
                    nowEpochMillis = nowEpochMillis,
                )
                fallbackWorkScheduler.cancelInexactFallbackWork("${itemType.name}:$canonicalId")
            } else {
                val entry = DirectBootTriggerEntry(
                    scheduleUuid = canonicalId,
                    triggerEpochMillis = effectiveTrigger,
                    itemType = itemType,
                )
                activeDirectBootEntries += entry
                armSingleTrigger(
                    entry = entry,
                    exactAllowed = exactAllowed,
                    isUnlocked = true,
                    nowEpochMillis = nowEpochMillis,
                )
            }
        }

        // 2. Reconcile scheduled SMS queue & hydrate any due pre-unlock sends
        val pendingMessages = ledgerDao.getPendingScheduledMessages()
        for (message in pendingMessages) {
            val canonicalUuid = message.scheduleUuid.lowercase()
            val lockedEntry = lockedEntriesByKey["${DirectBootItemType.SCHEDULED_SMS.name}:$canonicalUuid"]
            if (lockedEntry?.firedWhileLocked == true || message.scheduledForEpochMillis <= nowEpochMillis) {
                fallbackWorkScheduler.cancelInexactFallbackWork(
                    "${DirectBootItemType.SCHEDULED_SMS.name}:$canonicalUuid",
                )
                radioDispatcher.dispatchDueMessage(
                    scheduleUuid = canonicalUuid,
                    nowEpochMillis = nowEpochMillis,
                )
            } else {
                val entry = DirectBootTriggerEntry(
                    scheduleUuid = canonicalUuid,
                    triggerEpochMillis = message.scheduledForEpochMillis,
                    itemType = DirectBootItemType.SCHEDULED_SMS,
                )
                activeDirectBootEntries += entry
                armSingleTrigger(
                    entry = entry,
                    exactAllowed = exactAllowed,
                    isUnlocked = true,
                    nowEpochMillis = nowEpochMillis,
                )
            }
        }

        directBootIndexStore.replaceEntries(activeDirectBootEntries, nowEpochMillis)
        _armedDirectBootCount.value = activeDirectBootEntries.size
    }

    /**
     * Distinguishes device reboots (or stale timed-out sends) from normal same-session background
     * process restarts:
     * - On [ReconcileReason.BOOT_COMPLETED] or if `DISPATCHED_TO_RADIO` exceeded
     *   [RADIO_CALLBACK_GRACE_WINDOW_MILLIS], marks stuck parts `FAILED` and parent
     *   `NEEDS_ATTENTION` so the user decides without silent duplicate sends.
     * - Within [RADIO_CALLBACK_GRACE_WINDOW_MILLIS] on normal process restart, preserves
     *   `DISPATCHED_TO_RADIO` so `SmsManager` `PendingIntent` delivery updates completed segments
     *   to `SENT` instead of flagging `NEEDS_ATTENTION`.
     */
    private suspend fun reconcileInFlightRadioMessages(
        ledgerDao: ScheduledMessageLedgerDao,
        reason: ReconcileReason,
        nowEpochMillis: Long,
    ) {
        val isDeviceReboot = reason == ReconcileReason.BOOT_COMPLETED
        val allMessages = ledgerDao.getAllWithParts()
        for (bundle in allMessages) {
            if (bundle.message.state != ScheduledMessageState.SENDING.name) continue
            val inFlightParts = bundle.orderedParts.filter {
                it.state == ScheduledMessagePartState.DISPATCHED_TO_RADIO.name
            }
            if (inFlightParts.isEmpty()) continue

            val isStale = inFlightParts.any { part ->
                val dispatchedAt = part.dispatchedAtEpochMillis ?: bundle.message.updatedAtEpochMillis
                (nowEpochMillis - dispatchedAt) >= RADIO_CALLBACK_GRACE_WINDOW_MILLIS
            }

            if (isDeviceReboot || isStale) {
                for (part in inFlightParts) {
                    ledgerDao.updatePartRadioOutcome(
                        scheduleUuid = bundle.message.scheduleUuid,
                        partIndex = part.partIndex,
                        state = ScheduledMessagePartState.FAILED.name,
                        completedAtEpochMillis = nowEpochMillis,
                        radioResultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                        failureReason = "Interrupted by reboot before carrier confirmation",
                    )
                }
                ledgerDao.updateMessageState(
                    scheduleUuid = bundle.message.scheduleUuid,
                    state = ScheduledMessageState.NEEDS_ATTENTION.name,
                    updatedAtEpochMillis = nowEpochMillis,
                )
            }
        }
    }

    private suspend fun fireAndHydrateUnlockedReminder(
        scheduleId: String,
        firedInDirectBoot: Boolean,
        nowEpochMillis: Long,
    ) {
        val reminderDao = reminderDaoProvider.get()
        val schedule = reminderDao.getScheduleById(scheduleId) ?: return
        val reminder = reminderDao.getReminderWithSchedules(schedule.reminderId)?.reminder ?: return
        val reminderType = runCatching { ReminderType.valueOf(reminder.reminderType) }
            .getOrDefault(ReminderType.CUSTOM)

        reminderDao.markScheduleFired(
            scheduleId = schedule.scheduleId,
            firedAtEpochMillis = nowEpochMillis,
            firedInDirectBoot = firedInDirectBoot,
            updatedAtEpochMillis = nowEpochMillis,
        )

        val subtitleParts = buildList {
            reminder.providerName?.takeIf { it.isNotBlank() }?.let { add(it) }
            reminder.referenceCode?.takeIf { it.isNotBlank() }?.let { add("Ref $it") }
            if (firedInDirectBoot) add("Hydrated after Direct Boot unlock")
        }
        val subtitle = if (subtitleParts.isEmpty()) {
            "Tap to open reminder card"
        } else {
            subtitleParts.joinToString(" · ")
        }
        notificationHelper.postHydratedReminderAlert(
            scheduleId = schedule.scheduleId,
            reminderType = reminderType,
            title = reminder.title,
            subtitle = subtitle,
        )
    }

    private fun armSingleTrigger(
        entry: DirectBootTriggerEntry,
        exactAllowed: Boolean,
        isUnlocked: Boolean,
        nowEpochMillis: Long,
    ) {
        val appliedExact = armAlarmManagerOnly(entry, exactAllowed)
        if (isUnlocked) {
            val workKey = "${entry.itemType.name}:${entry.scheduleUuid.lowercase()}"
            if (appliedExact) {
                fallbackWorkScheduler.cancelInexactFallbackWork(workKey)
            } else {
                val delayMillis = (entry.triggerEpochMillis - nowEpochMillis).coerceAtLeast(0L)
                fallbackWorkScheduler.scheduleInexactFallbackWork(workKey, delayMillis)
            }
        }
    }

    /**
     * Arms [AlarmManager] with `setExactAndAllowWhileIdle` when exact alarms are permitted,
     * falling back automatically to `setAndAllowWhileIdle` on denial or [SecurityException].
     *
     * @return `true` if an exact alarm was set, `false` if inexact fallback was used.
     */
    private fun armAlarmManagerOnly(
        entry: DirectBootTriggerEntry,
        exactAllowed: Boolean,
    ): Boolean {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return false
        val pendingIntent = AlarmTriggerIntentFactory.createAlarmPendingIntent(
            context = context,
            itemType = entry.itemType,
            scheduleUuid = entry.scheduleUuid,
        )

        val canUseExact = exactAllowed &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms())

        if (canUseExact) {
            try {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    entry.triggerEpochMillis,
                    pendingIntent,
                )
                return true
            } catch (_: SecurityException) {
                // Android revoked SCHEDULE_EXACT_ALARM concurrently; fall through to inexact alarm
            }
        }

        alarmManager.setAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP,
            entry.triggerEpochMillis,
            pendingIntent,
        )
        return false
    }

    companion object {
        const val RADIO_CALLBACK_GRACE_WINDOW_MILLIS = 5 * 60 * 1_000L
        const val DEFAULT_REMINDER_SNOOZE_MILLIS = 15 * 60 * 1_000L
    }
}
