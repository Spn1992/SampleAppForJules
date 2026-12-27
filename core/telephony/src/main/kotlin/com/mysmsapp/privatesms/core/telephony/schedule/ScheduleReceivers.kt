package com.mysmsapp.privatesms.core.telephony.schedule

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeLifecycleReconciler
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import dagger.hilt.internal.GeneratedComponentManagerHolder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ScheduleReceiverEntryPoint {
    fun coordinatorLazy(): dagger.Lazy<DirectBootScheduleCoordinator>

    fun radioDispatcherLazy(): dagger.Lazy<ScheduledSmsRadioDispatcher>

    fun awayModeReconcilerLazy(): dagger.Lazy<AwayModeLifecycleReconciler>
}

/**
 * Non-exported, Direct Boot-aware lifecycle receiver registered in `AndroidManifest.xml` for:
 * - `android.intent.action.LOCKED_BOOT_COMPLETED`
 * - `android.intent.action.BOOT_COMPLETED`
 * - `android.intent.action.USER_UNLOCKED`
 * - `android.intent.action.MY_PACKAGE_REPLACED`
 * - `android.intent.action.TIME_SET`
 * - `android.intent.action.TIMEZONE_CHANGED`
 * - `android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`
 */
class ScheduleLifecycleReceiver() : BroadcastReceiver() {
    private var coordinatorOverride: DirectBootScheduleCoordinator? = null
    private var awayModeReconcilerOverride: AwayModeLifecycleReconciler? = null
    private var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    constructor(
        coordinator: DirectBootScheduleCoordinator,
        dispatcher: CoroutineDispatcher,
        awayModeReconciler: AwayModeLifecycleReconciler? = null,
    ) : this() {
        this.coordinatorOverride = coordinator
        this.awayModeReconcilerOverride = awayModeReconciler
        this.ioDispatcher = dispatcher
    }

    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        val reason = mapActionToReconcileReason(intent?.action) ?: return
        val appContext = context.applicationContext ?: context
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + ioDispatcher).launch {
            try {
                runCatching {
                    val coordinator =
                        coordinatorOverride ?: EntryPointAccessors
                            .fromApplication(
                                appContext,
                                ScheduleReceiverEntryPoint::class.java,
                            ).coordinatorLazy()
                            .get()
                    coordinator.reconcileAll(reason)
                }
                if (shouldReconcileAwayMode(reason)) {
                    runCatching {
                        val awayModeReconciler =
                            awayModeReconcilerOverride ?: resolveAwayModeReconciler(appContext)
                        awayModeReconciler?.reconcile()
                    }
                }
            } finally {
                pendingResult?.finish()
            }
        }
    }

    private fun resolveAwayModeReconciler(appContext: Context): AwayModeLifecycleReconciler? {
        if (appContext !is GeneratedComponentManagerHolder) return null
        return EntryPointAccessors
            .fromApplication(
                appContext,
                ScheduleReceiverEntryPoint::class.java,
            ).awayModeReconcilerLazy()
            .get()
    }

    companion object {
        const val ACTION_EXACT_ALARM_PERMISSION_CHANGED =
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED

        internal fun shouldReconcileAwayMode(reason: ReconcileReason): Boolean =
            when (reason) {
                ReconcileReason.BOOT_COMPLETED,
                ReconcileReason.USER_UNLOCKED,
                ReconcileReason.PACKAGE_REPLACED,
                ReconcileReason.TIME_OR_TIMEZONE_CHANGED,
                -> true

                else -> false
            }

        fun mapActionToReconcileReason(action: String?): ReconcileReason? =
            when (action) {
                Intent.ACTION_LOCKED_BOOT_COMPLETED -> ReconcileReason.LOCKED_BOOT_COMPLETED
                Intent.ACTION_BOOT_COMPLETED -> ReconcileReason.BOOT_COMPLETED
                Intent.ACTION_USER_UNLOCKED -> ReconcileReason.USER_UNLOCKED
                Intent.ACTION_MY_PACKAGE_REPLACED -> ReconcileReason.PACKAGE_REPLACED
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED,
                -> ReconcileReason.TIME_OR_TIMEZONE_CHANGED
                ACTION_EXACT_ALARM_PERMISSION_CHANGED -> ReconcileReason.EXACT_ALARM_PERMISSION_CHANGED
                else -> null
            }
    }
}

/**
 * Non-exported, Direct Boot-aware alarm trigger receiver handling reminder and scheduled SMS
 * wakeups both during Direct Boot (`!isUserUnlocked`) and after first unlock.
 */
class ScheduleTriggerReceiver() : BroadcastReceiver() {
    private var coordinatorOverride: DirectBootScheduleCoordinator? = null
    private var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    constructor(
        coordinator: DirectBootScheduleCoordinator,
        dispatcher: CoroutineDispatcher,
    ) : this() {
        this.coordinatorOverride = coordinator
        this.ioDispatcher = dispatcher
    }

    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        if (intent?.action != AlarmTriggerIntentFactory.ACTION_ALARM_TRIGGER) return
        val rawType = intent.getStringExtra(AlarmTriggerIntentFactory.EXTRA_ITEM_TYPE) ?: return
        val scheduleUuid = intent.getStringExtra(AlarmTriggerIntentFactory.EXTRA_SCHEDULE_UUID) ?: return
        val itemType = runCatching { DirectBootItemType.valueOf(rawType) }.getOrNull() ?: return

        val appContext = context.applicationContext ?: context
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + ioDispatcher).launch {
            try {
                runCatching {
                    val coordinator =
                        coordinatorOverride ?: EntryPointAccessors
                            .fromApplication(
                                appContext,
                                ScheduleReceiverEntryPoint::class.java,
                            ).coordinatorLazy()
                            .get()
                    coordinator.onAlarmTriggered(
                        itemType = itemType,
                        scheduleUuid = scheduleUuid,
                    )
                }
            } finally {
                pendingResult?.finish()
            }
        }
    }
}

/**
 * Non-exported per-segment `SmsManager` radio callback receiver.
 *
 * Uses deterministic `(schedule_uuid, part_index)` request codes and URI data so radio callbacks
 * delivered after background process death update `scheduled_message_parts` cleanly.
 */
class SmsSegmentSentReceiver() : BroadcastReceiver() {
    private var radioDispatcherOverride: ScheduledSmsRadioDispatcher? = null
    private var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    constructor(
        radioDispatcher: ScheduledSmsRadioDispatcher,
        dispatcher: CoroutineDispatcher,
    ) : this() {
        this.radioDispatcherOverride = radioDispatcher
        this.ioDispatcher = dispatcher
    }

    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        if (intent?.action != SmsSegmentSentIntentFactory.ACTION_SMS_SEGMENT_SENT) return
        val scheduleUuid =
            intent.getStringExtra(SmsSegmentSentIntentFactory.EXTRA_SCHEDULE_UUID)
                ?: intent.data?.pathSegments?.getOrNull(0)
                ?: return
        val partIndex =
            if (intent.hasExtra(SmsSegmentSentIntentFactory.EXTRA_PART_INDEX)) {
                intent.getIntExtra(SmsSegmentSentIntentFactory.EXTRA_PART_INDEX, -1)
            } else {
                intent.data
                    ?.pathSegments
                    ?.getOrNull(1)
                    ?.toIntOrNull() ?: -1
            }
        if (partIndex < 0) return

        val radioResultCode = resultCode
        val appContext = context.applicationContext ?: context
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + ioDispatcher).launch {
            try {
                runCatching {
                    val radioDispatcher =
                        radioDispatcherOverride ?: EntryPointAccessors
                            .fromApplication(
                                appContext,
                                ScheduleReceiverEntryPoint::class.java,
                            ).radioDispatcherLazy()
                            .get()
                    radioDispatcher.onSegmentRadioResult(
                        scheduleUuid = scheduleUuid,
                        partIndex = partIndex,
                        resultCode = radioResultCode,
                    )
                }
            } finally {
                pendingResult?.finish()
            }
        }
    }
}
