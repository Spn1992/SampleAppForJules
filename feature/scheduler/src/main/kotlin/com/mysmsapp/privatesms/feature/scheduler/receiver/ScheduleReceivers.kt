package com.mysmsapp.privatesms.feature.scheduler.receiver

import android.app.Activity
import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.mysmsapp.privatesms.domain.LifecycleReconcileTrigger
import com.mysmsapp.privatesms.domain.ScheduleOrchestrator
import com.mysmsapp.privatesms.feature.scheduler.engine.AndroidScheduleOrchestrator
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import dagger.hilt.internal.GeneratedComponentManagerHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ScheduleReceiverEntryPoint {
    fun scheduleOrchestrator(): ScheduleOrchestrator
    fun androidScheduleOrchestrator(): AndroidScheduleOrchestrator
}

/**
 * Resolves [ScheduleOrchestrator] from Hilt in production while permitting deterministic
 * test-injected orchestrators in plain Robolectric unit tests.
 */
object ScheduleOrchestratorLocator {
    @Volatile
    var testOverride: ScheduleOrchestrator? = null

    fun resolve(context: Context): ScheduleOrchestrator? {
        testOverride?.let { return it }
        val appContext = context.applicationContext ?: context
        if (appContext is GeneratedComponentManagerHolder) {
            return runCatching {
                EntryPointAccessors.fromApplication(
                    appContext,
                    ScheduleReceiverEntryPoint::class.java,
                ).scheduleOrchestrator()
            }.getOrNull()
        }
        return null
    }
}

/**
 * Non-exported, credential-encrypted (`android:directBootAware="false"`) lifecycle receiver
 * handling `BOOT_COMPLETED`, `ACTION_USER_UNLOCKED`, `MY_PACKAGE_REPLACED`, `TIME_SET`,
 * `TIMEZONE_CHANGED`, and `ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`.
 */
class ScheduleLifecycleReceiver(
    private val injectedOrchestrator: ScheduleOrchestrator? = null,
) : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val trigger = when (action) {
            Intent.ACTION_BOOT_COMPLETED -> LifecycleReconcileTrigger.BOOT_COMPLETED
            Intent.ACTION_USER_UNLOCKED -> LifecycleReconcileTrigger.USER_UNLOCKED
            Intent.ACTION_MY_PACKAGE_REPLACED -> LifecycleReconcileTrigger.PACKAGE_REPLACED
            Intent.ACTION_TIME_CHANGED -> LifecycleReconcileTrigger.TIME_CHANGED
            Intent.ACTION_TIMEZONE_CHANGED -> LifecycleReconcileTrigger.TIMEZONE_CHANGED
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED ->
                LifecycleReconcileTrigger.EXACT_ALARM_PERMISSION_CHANGED
            else -> return
        }

        val orchestrator = injectedOrchestrator ?: ScheduleOrchestratorLocator.resolve(context) ?: return
        val pendingResult = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try {
                when (trigger) {
                    LifecycleReconcileTrigger.BOOT_COMPLETED,
                    LifecycleReconcileTrigger.USER_UNLOCKED,
                    -> orchestrator.runPostUnlockCatchUpScan(trigger)

                    else -> orchestrator.reconcileAlarms(trigger)
                }
            } finally {
                pendingResult?.finish()
            }
        }
    }
}

/**
 * Non-exported receiver triggered by `AlarmManager` (`setAlarmClock`, `setExactAndAllowWhileIdle`,
 * or `setWindow`) when a scheduled reminder or scheduled SMS becomes due.
 */
class ScheduledAlarmTriggerReceiver(
    private val injectedOrchestrator: ScheduleOrchestrator? = null,
) : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_SCHEDULE_ALARM_TRIGGER) return
        val kind = intent.getStringExtra(EXTRA_KIND) ?: return
        val targetId = intent.getStringExtra(EXTRA_TARGET_ID) ?: return

        val orchestrator = injectedOrchestrator ?: ScheduleOrchestratorLocator.resolve(context) ?: return
        val pendingResult = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try {
                when (kind) {
                    KIND_REMINDER -> {
                        if (orchestrator is AndroidScheduleOrchestrator) {
                            orchestrator.fireDueReminder(targetId)
                        }
                    }
                    KIND_SCHEDULED_SMS -> {
                        orchestrator.dispatchDueScheduledSms(targetId)
                    }
                }
            } finally {
                pendingResult?.finish()
            }
        }
    }

    companion object {
        const val ACTION_SCHEDULE_ALARM_TRIGGER =
            "com.mysmsapp.privatesms.action.SCHEDULE_ALARM_TRIGGER"
        const val EXTRA_KIND = "extra_schedule_kind"
        const val EXTRA_TARGET_ID = "extra_schedule_target_id"
        const val KIND_REMINDER = "reminder"
        const val KIND_SCHEDULED_SMS = "scheduled_sms"
    }
}

/**
 * Non-exported receiver bound to deterministic per-segment `PendingIntent` request codes so
 * cellular radio completions survive background process reclamation.
 */
class SmsSegmentSentReceiver(
    private val injectedOrchestrator: ScheduleOrchestrator? = null,
) : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_SMS_SEGMENT_SENT) return
        val uriSegments = intent.data?.pathSegments.orEmpty()
        val scheduleUuid = intent.getStringExtra(EXTRA_SCHEDULE_UUID)
            ?: uriSegments.getOrNull(0)
            ?: return
        val partIndex = if (intent.hasExtra(EXTRA_PART_INDEX)) {
            intent.getIntExtra(EXTRA_PART_INDEX, -1)
        } else {
            uriSegments.getOrNull(1)?.toIntOrNull() ?: -1
        }
        if (partIndex < 0) return

        val requestCode = intent.getIntExtra(EXTRA_REQUEST_CODE, 0)
        val radioResult = resultCode
        val succeeded = radioResult == Activity.RESULT_OK

        val orchestrator = injectedOrchestrator ?: ScheduleOrchestratorLocator.resolve(context) ?: return
        val pendingResult = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try {
                orchestrator.onSegmentRadioCompletion(
                    scheduleUuid = scheduleUuid,
                    partIndex = partIndex,
                    requestCode = requestCode,
                    radioSucceeded = succeeded,
                    radioResultCode = radioResult,
                )
            } finally {
                pendingResult?.finish()
            }
        }
    }

    companion object {
        const val ACTION_SMS_SEGMENT_SENT =
            "com.mysmsapp.privatesms.action.SMS_SEGMENT_SENT"
        const val EXTRA_SCHEDULE_UUID = "extra_schedule_uuid"
        const val EXTRA_PART_INDEX = "extra_part_index"
        const val EXTRA_REQUEST_CODE = "extra_request_code"
    }
}

/**
 * `WorkManager` fallback worker paired with `AlarmManager.setWindow` when `SCHEDULE_EXACT_ALARM`
 * is denied or revoked on non-pinned items (`SPEC.md` Section 3).
 */
class ScheduleFallbackWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val kind = inputData.getString(KEY_KIND) ?: return Result.failure()
        val targetId = inputData.getString(KEY_TARGET_ID) ?: return Result.failure()
        val orchestrator = ScheduleOrchestratorLocator.resolve(applicationContext)
            ?: return Result.retry()

        when (kind) {
            ScheduledAlarmTriggerReceiver.KIND_REMINDER -> {
                if (orchestrator is AndroidScheduleOrchestrator) {
                    orchestrator.fireDueReminder(targetId)
                }
            }
            ScheduledAlarmTriggerReceiver.KIND_SCHEDULED_SMS -> {
                orchestrator.dispatchDueScheduledSms(targetId)
            }
        }
        return Result.success()
    }

    companion object {
        const val KEY_KIND = "schedule_kind"
        const val KEY_TARGET_ID = "schedule_target_id"
    }
}
