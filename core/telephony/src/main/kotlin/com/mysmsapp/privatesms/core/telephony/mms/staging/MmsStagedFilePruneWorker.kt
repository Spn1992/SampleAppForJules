package com.mysmsapp.privatesms.core.telephony.mms.staging

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Offline-safe [CoroutineWorker] that sweeps orphaned staged MMS PDU files from
 * `cacheDir/mms_pdu_staging/` if a carrier `PendingIntent` never returned or the
 * process died mid-transfer.
 *
 * Uses [NetworkType.NOT_REQUIRED] and zero foreground services so it executes identically
 * in both `standard` and `offline` builds without `INTERNET` or `FOREGROUND_SERVICE`.
 */
class MmsStagedFilePruneWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val maxAgeMs =
            inputData
                .getLong(
                    KEY_MAX_AGE_MS,
                    MmsPduStagingStore.DEFAULT_ORPHAN_MAX_AGE_MS,
                ).coerceAtLeast(0L)

        return runCatching {
            val store = MmsPduStagingStore(applicationContext)
            val pruned = store.pruneOrphanedFiles(maxAgeMillis = maxAgeMs)
            Result.success(workDataOf(KEY_PRUNED_COUNT to pruned))
        }.getOrElse {
            Result.retry()
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME: String = "privatesms_mms_staged_pdu_prune"
        const val KEY_MAX_AGE_MS: String = "max_age_ms"
        const val KEY_PRUNED_COUNT: String = "pruned_count"
        const val DEFAULT_INITIAL_DELAY_MINUTES: Long = 35L
    }
}

interface MmsStagedFilePruneScheduler {
    fun scheduleOrphanPrune(
        initialDelayMinutes: Long = MmsStagedFilePruneWorker.DEFAULT_INITIAL_DELAY_MINUTES,
        maxAgeMillis: Long = MmsPduStagingStore.DEFAULT_ORPHAN_MAX_AGE_MS,
    )
}

@Singleton
class WorkManagerMmsStagedFilePruneScheduler
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : MmsStagedFilePruneScheduler {
        override fun scheduleOrphanPrune(
            initialDelayMinutes: Long,
            maxAgeMillis: Long,
        ) {
            val constraints =
                Constraints
                    .Builder()
                    .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                    .build()

            val request =
                OneTimeWorkRequestBuilder<MmsStagedFilePruneWorker>()
                    .setConstraints(constraints)
                    .setInitialDelay(initialDelayMinutes.coerceAtLeast(1L), TimeUnit.MINUTES)
                    .setInputData(workDataOf(MmsStagedFilePruneWorker.KEY_MAX_AGE_MS to maxAgeMillis))
                    .build()

            runCatching {
                WorkManager.getInstance(context).enqueueUniqueWork(
                    MmsStagedFilePruneWorker.UNIQUE_WORK_NAME,
                    ExistingWorkPolicy.REPLACE,
                    request,
                )
            }
        }
    }
