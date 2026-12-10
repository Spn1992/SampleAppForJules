package com.mysmsapp.privatesms.feature.scheduler.engine

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import android.telephony.SmsManager
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.mysmsapp.privatesms.core.database.AlarmOptInScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.model.DeterministicPartRequestCode
import com.mysmsapp.privatesms.core.model.ScheduleDeliveryTier
import com.mysmsapp.privatesms.feature.scheduler.receiver.ScheduleFallbackWorker
import com.mysmsapp.privatesms.feature.scheduler.receiver.ScheduledAlarmTriggerReceiver
import com.mysmsapp.privatesms.feature.scheduler.receiver.SmsSegmentSentReceiver
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

interface UserUnlockChecker {
    fun isUserUnlocked(): Boolean
}

@Singleton
class AndroidUserUnlockChecker @Inject constructor(
    @ApplicationContext private val context: Context,
) : UserUnlockChecker {
    override fun isUserUnlocked(): Boolean {
        val userManager = context.getSystemService(UserManager::class.java)
        return userManager?.isUserUnlocked ?: true
    }
}

interface ExactAlarmCapabilityChecker {
    fun canScheduleExactAlarms(): Boolean
}

@Singleton
class AndroidExactAlarmCapabilityChecker @Inject constructor(
    @ApplicationContext private val context: Context,
) : ExactAlarmCapabilityChecker {
    override fun canScheduleExactAlarms(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return true
        }
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return false
        return alarmManager.canScheduleExactAlarms()
    }
}

object ExactAlarmSettingsIntents {
    /**
     * Builds the system exact-alarm settings intent on Android 12+ (`API 31+`) per `docs/PERMISSIONS.md`,
     * falling back to App Info on older platform releases.
     */
    fun createExactAlarmSettingsIntent(context: Context): Intent {
        val packageUri = Uri.fromParts("package", context.packageName, null)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri)
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
        }
    }
}

interface AlarmSchedulerGateway {
    fun registerReminderTrigger(
        scheduleId: String,
        triggerEpochMillis: Long,
        tier: ScheduleDeliveryTier,
        nowMillis: Long,
    )

    fun cancelReminderTrigger(scheduleId: String)

    fun registerScheduledSmsTrigger(
        scheduleUuid: String,
        triggerEpochMillis: Long,
        tier: ScheduleDeliveryTier,
        nowMillis: Long,
    )

    fun cancelScheduledSmsTrigger(scheduleUuid: String)

    companion object {
        /** 10-minute OS window used when degrading standard alarms (`SPEC.md` Section 3). */
        const val INEXACT_WINDOW_MILLIS: Long = 10L * 60_000L
    }
}

@Singleton
class AndroidAlarmSchedulerGateway @Inject constructor(
    @ApplicationContext private val context: Context,
) : AlarmSchedulerGateway {

    override fun registerReminderTrigger(
        scheduleId: String,
        triggerEpochMillis: Long,
        tier: ScheduleDeliveryTier,
        nowMillis: Long,
    ) {
        val requestCode = DeterministicPartRequestCode.forReminderSchedule(scheduleId)
        val pendingIntent = buildTriggerPendingIntent(
            kind = ScheduledAlarmTriggerReceiver.KIND_REMINDER,
            targetId = scheduleId,
            requestCode = requestCode,
        )
        registerTriggerInternal(
            uniqueFallbackWorkName = reminderFallbackWorkName(scheduleId),
            kind = ScheduledAlarmTriggerReceiver.KIND_REMINDER,
            targetId = scheduleId,
            triggerEpochMillis = triggerEpochMillis,
            tier = tier,
            operation = pendingIntent,
            requestCode = requestCode,
            nowMillis = nowMillis,
        )
    }

    override fun cancelReminderTrigger(scheduleId: String) {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val requestCode = DeterministicPartRequestCode.forReminderSchedule(scheduleId)
        val pendingIntent = buildTriggerPendingIntent(
            kind = ScheduledAlarmTriggerReceiver.KIND_REMINDER,
            targetId = scheduleId,
            requestCode = requestCode,
        )
        alarmManager?.cancel(pendingIntent)
        cancelFallbackWorkSafely(reminderFallbackWorkName(scheduleId))
    }

    override fun registerScheduledSmsTrigger(
        scheduleUuid: String,
        triggerEpochMillis: Long,
        tier: ScheduleDeliveryTier,
        nowMillis: Long,
    ) {
        val requestCode = DeterministicPartRequestCode.forScheduledMessage(scheduleUuid)
        val pendingIntent = buildTriggerPendingIntent(
            kind = ScheduledAlarmTriggerReceiver.KIND_SCHEDULED_SMS,
            targetId = scheduleUuid,
            requestCode = requestCode,
        )
        registerTriggerInternal(
            uniqueFallbackWorkName = messageFallbackWorkName(scheduleUuid),
            kind = ScheduledAlarmTriggerReceiver.KIND_SCHEDULED_SMS,
            targetId = scheduleUuid,
            triggerEpochMillis = triggerEpochMillis,
            tier = tier,
            operation = pendingIntent,
            requestCode = requestCode,
            nowMillis = nowMillis,
        )
    }

    override fun cancelScheduledSmsTrigger(scheduleUuid: String) {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val requestCode = DeterministicPartRequestCode.forScheduledMessage(scheduleUuid)
        val pendingIntent = buildTriggerPendingIntent(
            kind = ScheduledAlarmTriggerReceiver.KIND_SCHEDULED_SMS,
            targetId = scheduleUuid,
            requestCode = requestCode,
        )
        alarmManager?.cancel(pendingIntent)
        cancelFallbackWorkSafely(messageFallbackWorkName(scheduleUuid))
    }

    private fun registerTriggerInternal(
        uniqueFallbackWorkName: String,
        kind: String,
        targetId: String,
        triggerEpochMillis: Long,
        tier: ScheduleDeliveryTier,
        operation: PendingIntent,
        requestCode: Int,
        nowMillis: Long,
    ) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        alarmManager.cancel(operation)

        when (tier) {
            ScheduleDeliveryTier.ALARM_CLOCK -> {
                cancelFallbackWorkSafely(uniqueFallbackWorkName)
                val showIntent = buildShowAppPendingIntent(requestCode)
                val clockInfo = AlarmManager.AlarmClockInfo(triggerEpochMillis, showIntent)
                alarmManager.setAlarmClock(clockInfo, operation)
            }

            ScheduleDeliveryTier.EXACT_ALLOW_WHILE_IDLE -> {
                cancelFallbackWorkSafely(uniqueFallbackWorkName)
                try {
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerEpochMillis,
                        operation,
                    )
                } catch (_: SecurityException) {
                    // Defensive fallback if SCHEDULE_EXACT_ALARM was revoked mid-call.
                    scheduleInexactWindowAndWork(
                        alarmManager = alarmManager,
                        uniqueFallbackWorkName = uniqueFallbackWorkName,
                        kind = kind,
                        targetId = targetId,
                        triggerEpochMillis = triggerEpochMillis,
                        operation = operation,
                        nowMillis = nowMillis,
                    )
                }
            }

            ScheduleDeliveryTier.INEXACT_WINDOW_AND_WORK -> {
                scheduleInexactWindowAndWork(
                    alarmManager = alarmManager,
                    uniqueFallbackWorkName = uniqueFallbackWorkName,
                    kind = kind,
                    targetId = targetId,
                    triggerEpochMillis = triggerEpochMillis,
                    operation = operation,
                    nowMillis = nowMillis,
                )
            }
        }
    }

    private fun scheduleInexactWindowAndWork(
        alarmManager: AlarmManager,
        uniqueFallbackWorkName: String,
        kind: String,
        targetId: String,
        triggerEpochMillis: Long,
        operation: PendingIntent,
        nowMillis: Long,
    ) {
        alarmManager.setWindow(
            AlarmManager.RTC_WAKEUP,
            triggerEpochMillis,
            AlarmSchedulerGateway.INEXACT_WINDOW_MILLIS,
            operation,
        )
        enqueueFallbackWorkSafely(
            uniqueWorkName = uniqueFallbackWorkName,
            kind = kind,
            targetId = targetId,
            delayMillis = (triggerEpochMillis - nowMillis).coerceAtLeast(0L),
        )
    }

    private fun enqueueFallbackWorkSafely(
        uniqueWorkName: String,
        kind: String,
        targetId: String,
        delayMillis: Long,
    ) {
        runCatching {
            val workData = Data.Builder()
                .putString(ScheduleFallbackWorker.KEY_KIND, kind)
                .putString(ScheduleFallbackWorker.KEY_TARGET_ID, targetId)
                .build()
            val request = OneTimeWorkRequestBuilder<ScheduleFallbackWorker>()
                .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
                .setInputData(workData)
                .addTag(FALLBACK_WORK_TAG)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                uniqueWorkName,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }
    }

    private fun cancelFallbackWorkSafely(uniqueWorkName: String) {
        runCatching {
            WorkManager.getInstance(context).cancelUniqueWork(uniqueWorkName)
        }
    }

    private fun buildTriggerPendingIntent(
        kind: String,
        targetId: String,
        requestCode: Int,
    ): PendingIntent {
        val intent = Intent(context, ScheduledAlarmTriggerReceiver::class.java).apply {
            action = ScheduledAlarmTriggerReceiver.ACTION_SCHEDULE_ALARM_TRIGGER
            data = Uri.parse("privatesms://alarm-trigger/$kind/$targetId")
            putExtra(ScheduledAlarmTriggerReceiver.EXTRA_KIND, kind)
            putExtra(ScheduledAlarmTriggerReceiver.EXTRA_TARGET_ID, targetId)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun buildShowAppPendingIntent(requestCode: Int): PendingIntent? {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: return null
        return PendingIntent.getActivity(
            context,
            requestCode,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val FALLBACK_WORK_TAG = "privatesms_inexact_schedule_fallback"

        fun reminderFallbackWorkName(scheduleId: String): String =
            "privatesms_reminder_fallback_$scheduleId"

        fun messageFallbackWorkName(scheduleUuid: String): String =
            "privatesms_sms_fallback_$scheduleUuid"
    }
}

/**
 * Deterministic GSM-7 / UCS-2 segment splitter fallback used alongside `SmsManager.divideMessage`
 * so segmentation stays identical across Android devices and headless JVM tests.
 */
object SmsSegmentSplitter {
    private const val GSM_SINGLE_LIMIT = 160
    private const val GSM_CONCAT_LIMIT = 153
    private const val UCS2_SINGLE_LIMIT = 70
    private const val UCS2_CONCAT_LIMIT = 67

    fun splitDeterministic(bodyText: String): List<String> {
        if (bodyText.isEmpty()) return listOf("")
        val isAsciiGsmCompatible = bodyText.all { ch -> ch.code in 0x20..0x7E || ch == '\n' || ch == '\r' }
        val singleLimit = if (isAsciiGsmCompatible) GSM_SINGLE_LIMIT else UCS2_SINGLE_LIMIT
        val concatLimit = if (isAsciiGsmCompatible) GSM_CONCAT_LIMIT else UCS2_CONCAT_LIMIT

        if (bodyText.length <= singleLimit) {
            return listOf(bodyText)
        }
        return bodyText.chunked(concatLimit)
    }
}

interface SmsRadioGateway {
    fun divideMessage(bodyText: String, subId: Int?): List<String>

    fun dispatchSegments(
        subId: Int?,
        recipientAddress: String,
        totalParts: Int,
        partsToDispatch: List<AlarmOptInScheduledMessagePartEntity>,
    )
}

@Singleton
class AndroidSmsRadioGateway @Inject constructor(
    @ApplicationContext private val context: Context,
) : SmsRadioGateway {

    override fun divideMessage(bodyText: String, subId: Int?): List<String> {
        val divided = runCatching {
            resolveSmsManager(subId)?.divideMessage(bodyText)
        }.getOrNull()
        return if (!divided.isNullOrEmpty()) {
            divided.toList()
        } else {
            SmsSegmentSplitter.splitDeterministic(bodyText)
        }
    }

    override fun dispatchSegments(
        subId: Int?,
        recipientAddress: String,
        totalParts: Int,
        partsToDispatch: List<AlarmOptInScheduledMessagePartEntity>,
    ) {
        if (partsToDispatch.isEmpty()) return
        val smsManager = resolveSmsManager(subId)
            ?: throw IllegalStateException("SmsManager unavailable on this device")

        val sortedParts = partsToDispatch.sortedBy { it.partIndex }
        val sentIntents = sortedParts.map(::buildSegmentSentPendingIntent)

        if (totalParts > 1 && sortedParts.size == totalParts) {
            smsManager.sendMultipartTextMessage(
                recipientAddress,
                null,
                ArrayList(sortedParts.map { it.segmentText }),
                ArrayList(sentIntents),
                null,
            )
        } else {
            // Partial retry (or single-part message): dispatch ONLY the unsent/failed segments
            // so already-SENT segments are never re-transmitted.
            for (i in sortedParts.indices) {
                smsManager.sendTextMessage(
                    recipientAddress,
                    null,
                    sortedParts[i].segmentText,
                    sentIntents[i],
                    null,
                )
            }
        }
    }

    fun buildSegmentSentPendingIntent(part: AlarmOptInScheduledMessagePartEntity): PendingIntent {
        val intent = Intent(context, SmsSegmentSentReceiver::class.java).apply {
            action = SmsSegmentSentReceiver.ACTION_SMS_SEGMENT_SENT
            data = Uri.parse("privatesms://scheduled-part/${part.scheduleUuid}/${part.partIndex}")
            putExtra(SmsSegmentSentReceiver.EXTRA_SCHEDULE_UUID, part.scheduleUuid)
            putExtra(SmsSegmentSentReceiver.EXTRA_PART_INDEX, part.partIndex)
            putExtra(SmsSegmentSentReceiver.EXTRA_REQUEST_CODE, part.pendingIntentRequestCode)
        }
        return PendingIntent.getBroadcast(
            context,
            part.pendingIntentRequestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    @Suppress("DEPRECATION")
    private fun resolveSmsManager(subId: Int?): SmsManager? {
        val base = context.getSystemService(SmsManager::class.java) ?: SmsManager.getDefault()
        if (subId == null) return base
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            base?.createForSubscriptionId(subId)
        } else {
            SmsManager.getSmsManagerForSubscriptionId(subId)
        }
    }
}
