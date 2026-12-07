package com.mysmsapp.privatesms.feature.applock

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit

@EntryPoint
@InstallIn(SingletonComponent::class)
interface DualModeCustodyWorkerEntryPoint {
    fun dualModeCustodyRepository(): DualModeCustodyRepository
}

/**
 * `WorkManager` background job that purges Recycle Bin rows older than 30 days from both
 * `TelephonyProvider` and SQLCipher when the app holds `ROLE_SMS` (`Requirement 4`), and pauses
 * provider deletes without data loss whenever `ROLE_SMS` is not held (`Guardrail 5`).
 */
class ExpiredTrashPurgeWorker(
    appContext: Context,
    workerParams: WorkerParameters,
    private val overrideRepository: DualModeCustodyRepository? = null,
    private val clockNowMillis: () -> Long = { System.currentTimeMillis() },
) : CoroutineWorker(appContext, workerParams) {

    constructor(
        appContext: Context,
        workerParams: WorkerParameters,
    ) : this(
        appContext = appContext,
        workerParams = workerParams,
        overrideRepository = null,
        clockNowMillis = { System.currentTimeMillis() },
    )

    override suspend fun doWork(): Result {
        val repository = overrideRepository ?: EntryPointAccessors.fromApplication(
            applicationContext,
            DualModeCustodyWorkerEntryPoint::class.java,
        ).dualModeCustodyRepository()

        return when (repository.purgeExpiredRecycleBin(EpochMillis(clockNowMillis()))) {
            TrashPurgeOutcome.PausedRoleNotHeld -> {
                // Guardrail 5: Pause expired Recycle Bin deletes cleanly until ROLE_SMS returns.
                Result.success()
            }
            is TrashPurgeOutcome.Purged -> Result.success()
        }
    }

    companion object {
        const val UNIQUE_PERIODIC_WORK_NAME = "privatesms_expired_recycle_bin_purge_periodic"
        const val UNIQUE_IMMEDIATE_WORK_NAME = "privatesms_expired_recycle_bin_purge_now"
    }
}

object TrashPurgeScheduler {

    /**
     * Schedules the daily periodic 30-day Recycle Bin expiry job via `WorkManager`.
     */
    fun ensurePeriodicPurgeScheduled(workManager: WorkManager) {
        val request = PeriodicWorkRequestBuilder<ExpiredTrashPurgeWorker>(
            repeatInterval = 12L,
            repeatIntervalTimeUnit = TimeUnit.HOURS,
        ).build()

        workManager.enqueueUniquePeriodicWork(
            ExpiredTrashPurgeWorker.UNIQUE_PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    /**
     * Triggers an immediate catch-up purge when the app regains `RoleManager.ROLE_SMS` so any
     * Recycle Bin items that crossed the 30-day boundary while paused are cleaned up promptly.
     */
    fun enqueueImmediateCatchUpPurge(workManager: WorkManager) {
        val request = OneTimeWorkRequestBuilder<ExpiredTrashPurgeWorker>().build()
        workManager.enqueueUniqueWork(
            ExpiredTrashPurgeWorker.UNIQUE_IMMEDIATE_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }
}
