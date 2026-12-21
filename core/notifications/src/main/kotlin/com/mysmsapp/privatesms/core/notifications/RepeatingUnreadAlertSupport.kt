package com.mysmsapp.privatesms.core.notifications

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.model.SmsCategory
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Effective repeating unread alert configuration (interval in minutes, `0` = off; and max repeat
 * count per unread burst).
 */
data class RepeatingUnreadAlertConfig(
    val intervalMinutes: Int = NotificationActionContract.DEFAULT_REPEAT_UNREAD_INTERVAL_MINUTES,
    val maxRepeats: Int = NotificationActionContract.DEFAULT_REPEAT_UNREAD_MAX_COUNT,
) {
    val isEnabled: Boolean
        get() = intervalMinutes > 0 && maxRepeats > 0

    companion object {
        const val MIN_INTERVAL_MINUTES = 0
        const val MAX_INTERVAL_MINUTES = 60
        const val MIN_MAX_REPEATS = 1
        const val MAX_MAX_REPEATS = 10

        fun normalizeIntervalMinutes(raw: Int): Int = raw.coerceIn(MIN_INTERVAL_MINUTES, MAX_INTERVAL_MINUTES)

        fun normalizeMaxRepeats(raw: Int): Int = raw.coerceIn(MIN_MAX_REPEATS, MAX_MAX_REPEATS)
    }
}

/**
 * Encrypted metadata helper for resolving global and per-conversation repeating unread alert
 * preferences in [AppMetadataDao] without touching Room schema.
 */
object RepeatingUnreadAlertPreferencesResolver {
    fun candidateConversationRepeatMetadataKeys(
        threadId: Long?,
        sender: String?,
    ): List<String> =
        PerThreadNotificationChannelManager
            .candidateThreadKeys(threadId = threadId, sender = sender)
            .map { threadKey ->
                "${NotificationActionContract.METADATA_KEY_CONVERSATION_REPEAT_INTERVAL_PREFIX}$threadKey"
            }

    suspend fun setConversationRepeatIntervalOverride(
        appMetadataDao: AppMetadataDao,
        threadId: Long?,
        sender: String?,
        intervalMinutes: Int?,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        val canonicalKey =
            PerThreadNotificationChannelManager.canonicalThreadKey(threadId = threadId, sender = sender)
                ?: return
        val metadataKey = "${NotificationActionContract.METADATA_KEY_CONVERSATION_REPEAT_INTERVAL_PREFIX}$canonicalKey"
        if (intervalMinutes == null) {
            appMetadataDao.deleteByKey(metadataKey)
        } else {
            val normalized = RepeatingUnreadAlertConfig.normalizeIntervalMinutes(intervalMinutes)
            appMetadataDao.upsertValue(
                key = metadataKey,
                value = normalized.toString(),
                nowMillis = nowMillis,
            )
        }
    }

    suspend fun resolveEffectiveConfigSuspend(
        appMetadataDao: AppMetadataDao?,
        threadId: Long?,
        sender: String?,
    ): RepeatingUnreadAlertConfig {
        val dao = appMetadataDao ?: return RepeatingUnreadAlertConfig()
        return runCatching {
            val globalInterval =
                dao
                    .getByKey(NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_INTERVAL_MINUTES)
                    ?.metadataValue
                    ?.trim()
                    ?.toIntOrNull()
                    ?.let(RepeatingUnreadAlertConfig::normalizeIntervalMinutes)
                    ?: NotificationActionContract.DEFAULT_REPEAT_UNREAD_INTERVAL_MINUTES
            val globalMaxRepeats =
                dao
                    .getByKey(NotificationActionContract.METADATA_KEY_REPEAT_UNREAD_MAX_COUNT)
                    ?.metadataValue
                    ?.trim()
                    ?.toIntOrNull()
                    ?.let(RepeatingUnreadAlertConfig::normalizeMaxRepeats)
                    ?: NotificationActionContract.DEFAULT_REPEAT_UNREAD_MAX_COUNT
            val conversationOverrideInterval =
                candidateConversationRepeatMetadataKeys(threadId = threadId, sender = sender)
                    .firstNotNullOfOrNull { key ->
                        dao
                            .getByKey(key)
                            ?.metadataValue
                            ?.trim()
                            ?.toIntOrNull()
                            ?.let(RepeatingUnreadAlertConfig::normalizeIntervalMinutes)
                    }
            RepeatingUnreadAlertConfig(
                intervalMinutes = conversationOverrideInterval ?: globalInterval,
                maxRepeats = globalMaxRepeats,
            )
        }.getOrElse { throwable ->
            if (throwable is CancellationException) throw throwable
            RepeatingUnreadAlertConfig()
        }
    }

    fun isEligibleForRepeatingUnreadAlert(
        baseChannelId: String,
        resolvedAlertLevel: ConversationAlertLevel,
        isMutedSender: Boolean,
        isScamOrPhishing: Boolean,
        effectiveCategory: SmsCategory?,
    ): Boolean {
        if (isMutedSender) return false
        if (resolvedAlertLevel == ConversationAlertLevel.MUTED || resolvedAlertLevel == ConversationAlertLevel.SILENT) {
            return false
        }
        if (
            baseChannelId == NotificationChannelRouter.CHANNEL_OTP ||
            baseChannelId == NotificationChannelRouter.CHANNEL_PROMOTIONS ||
            baseChannelId == NotificationChannelRouter.CHANNEL_VAULT_DISCREET
        ) {
            return false
        }
        if (
            isScamOrPhishing ||
            effectiveCategory == SmsCategory.SPAM ||
            effectiveCategory == SmsCategory.PROMOTIONS
        ) {
            return false
        }
        return true
    }
}

/**
 * Schedules and cancels privacy-safe repeating unread alert jobs keyed by [notificationId].
 * Only non-PII identifiers are ever passed to the underlying scheduler.
 */
interface RepeatingUnreadAlertScheduler {
    fun scheduleNextRepeat(
        notificationId: Int,
        threadId: Long?,
        attemptIndex: Int,
        maxRepeats: Int,
        intervalMinutes: Int,
    )

    fun cancelRepeat(notificationId: Int)

    fun cancelAllRepeats()
}

@Singleton
class WorkManagerRepeatingUnreadAlertScheduler
    @Inject
    constructor(
        @dagger.hilt.android.qualifiers.ApplicationContext private val context: Context,
    ) : RepeatingUnreadAlertScheduler {
        override fun scheduleNextRepeat(
            notificationId: Int,
            threadId: Long?,
            attemptIndex: Int,
            maxRepeats: Int,
            intervalMinutes: Int,
        ) {
            if (notificationId <= 0 || intervalMinutes <= 0) {
                return
            }
            if (attemptIndex <= 0 || attemptIndex > maxRepeats) {
                return
            }
            val inputData =
                Data
                    .Builder()
                    .putInt(RepeatingUnreadAlertWorker.KEY_NOTIFICATION_ID, notificationId)
                    .putLong(RepeatingUnreadAlertWorker.KEY_THREAD_ID, threadId ?: -1L)
                    .putInt(RepeatingUnreadAlertWorker.KEY_ATTEMPT_INDEX, attemptIndex)
                    .putInt(RepeatingUnreadAlertWorker.KEY_MAX_REPEATS, maxRepeats)
                    .putInt(RepeatingUnreadAlertWorker.KEY_INTERVAL_MINUTES, intervalMinutes)
                    .build()
            val request =
                OneTimeWorkRequestBuilder<RepeatingUnreadAlertWorker>()
                    .setInitialDelay(intervalMinutes.toLong(), TimeUnit.MINUTES)
                    .setInputData(inputData)
                    .addTag(WORK_TAG)
                    .build()
            runCatching {
                WorkManager
                    .getInstance(context)
                    .enqueueUniqueWork(
                        uniqueWorkName(notificationId),
                        ExistingWorkPolicy.REPLACE,
                        request,
                    )
            }
        }

        override fun cancelRepeat(notificationId: Int) {
            if (notificationId <= 0) return
            runCatching {
                WorkManager.getInstance(context).cancelUniqueWork(uniqueWorkName(notificationId))
            }
        }

        override fun cancelAllRepeats() {
            Companion.cancelAllRepeats(context)
        }

        companion object {
            const val WORK_TAG = "repeat_unread_alert"
            private const val UNIQUE_WORK_PREFIX = "repeat_unread_alert_"

            fun uniqueWorkName(notificationId: Int): String = "$UNIQUE_WORK_PREFIX$notificationId"

            fun cancelAllRepeats(context: Context) {
                runCatching {
                    WorkManager.getInstance(context).cancelAllWorkByTag(WORK_TAG)
                }
            }
        }
    }

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface RepeatingUnreadAlertWorkerEntryPoint {
    fun smsNotificationDispatcher(): SmsNotificationDispatcher
}

/**
 * WorkManager worker for repeating unread alerts. Uses the standard 2-arg constructor so
 * `DelegatingWorkerFactory` fallback instantiation works without modifying `:app`.
 * Input data contains ONLY non-PII numeric identifiers.
 */
class RepeatingUnreadAlertWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        val notificationId = inputData.getInt(KEY_NOTIFICATION_ID, -1)
        val rawThreadId = inputData.getLong(KEY_THREAD_ID, -1L)
        val threadId = rawThreadId.takeIf { it > 0L }
        val attemptIndex = inputData.getInt(KEY_ATTEMPT_INDEX, 0)
        val maxRepeats = inputData.getInt(KEY_MAX_REPEATS, 0)
        val intervalMinutes = inputData.getInt(KEY_INTERVAL_MINUTES, 0)
        if (notificationId <= 0 || intervalMinutes <= 0) {
            return Result.success()
        }
        if (attemptIndex <= 0 || maxRepeats <= 0) {
            return Result.success()
        }

        val dispatcher =
            testDispatcherOverride ?: runCatching {
                EntryPointAccessors
                    .fromApplication(
                        applicationContext,
                        RepeatingUnreadAlertWorkerEntryPoint::class.java,
                    ).smsNotificationDispatcher()
            }.getOrNull() ?: return Result.success()

        runCatching {
            dispatcher.handleRepeatingUnreadAlertSuspend(
                notificationId = notificationId,
                threadId = threadId,
                attemptIndex = attemptIndex,
                maxRepeats = maxRepeats,
                intervalMinutes = intervalMinutes,
            )
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }
        return Result.success()
    }

    companion object {
        const val KEY_NOTIFICATION_ID = "notification_id"
        const val KEY_THREAD_ID = "thread_id"
        const val KEY_ATTEMPT_INDEX = "attempt_index"
        const val KEY_MAX_REPEATS = "max_repeats"
        const val KEY_INTERVAL_MINUTES = "interval_minutes"

        @VisibleForTesting
        @Volatile
        internal var testDispatcherOverride: SmsNotificationDispatcher? = null
    }
}
