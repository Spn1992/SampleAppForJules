package com.mysmsapp.privatesms.pipeline

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.mysmsapp.privatesms.core.database.IndexingCheckpointEntity
import com.mysmsapp.privatesms.core.telephony.InboxIndexingScheduler
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * Durable WorkManager worker running [MessageIntelligencePipeline] in checkpointed batches.
 * Stops immediately if [TelephonyAccessGuard] reports incomplete onboarding or revoked `ROLE_SMS`.
 */
class InboxIndexingWorker(
    appContext: Context,
    workerParams: WorkerParameters,
    private val pipeline: MessageIntelligencePipeline,
    private val telephonyAccessGuard: TelephonyAccessGuard,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        if (!telephonyAccessGuard.canReadHistoricalTelephony()) {
            return Result.success(
                workDataOf(KEY_STATUS to IndexingCheckpointEntity.STATUS_PAUSED_ROLE_LOST),
            )
        }
        val mode = inputData.getString(KEY_MODE) ?: MODE_INDEX_AND_REINDEX
        return try {
            if (mode == MODE_TARGETED_REINDEX) {
                val (reindexed, _) = pipeline.runTargetedReindexPass()
                Result.success(
                    workDataOf(
                        KEY_STATUS to IndexingCheckpointEntity.STATUS_COMPLETED,
                        KEY_REINDEXED_COUNT to reindexed,
                    ),
                )
            } else {
                val passResult = pipeline.runCheckpointedIndexPass()
                Result.success(
                    workDataOf(
                        KEY_STATUS to passResult.status,
                        KEY_PROCESSED_COUNT to passResult.processedCount,
                        KEY_TOTAL_COUNT to passResult.totalCount,
                        KEY_REINDEXED_COUNT to passResult.reindexedMessages,
                    ),
                )
            }
        } catch (_: SecurityException) {
            Result.success(
                workDataOf(KEY_STATUS to IndexingCheckpointEntity.STATUS_PAUSED_ROLE_LOST),
            )
        }
    }

    companion object {
        const val UNIQUE_INDEX_WORK_NAME = "privatesms_offline_inbox_indexing"
        const val UNIQUE_REINDEX_WORK_NAME = "privatesms_offline_targeted_reindex"
        const val KEY_MODE = "mode"
        const val KEY_STATUS = "status"
        const val KEY_PROCESSED_COUNT = "processed_count"
        const val KEY_TOTAL_COUNT = "total_count"
        const val KEY_REINDEXED_COUNT = "reindexed_count"
        const val MODE_INDEX_AND_REINDEX = "index_and_reindex"
        const val MODE_TARGETED_REINDEX = "targeted_reindex"
    }
}

/**
 * Custom [WorkerFactory] injecting [MessageIntelligencePipeline] and [TelephonyAccessGuard]
 * into [InboxIndexingWorker] without requiring additional Hilt WorkManager dependencies.
 */
@Singleton
class PrivateSmsWorkerFactory @Inject constructor(
    private val pipelineProvider: Provider<MessageIntelligencePipeline>,
    private val accessGuardProvider: Provider<TelephonyAccessGuard>,
) : WorkerFactory() {

    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters,
    ): ListenableWorker? = when (workerClassName) {
        InboxIndexingWorker::class.java.name -> InboxIndexingWorker(
            appContext = appContext,
            workerParams = workerParameters,
            pipeline = pipelineProvider.get(),
            telephonyAccessGuard = accessGuardProvider.get(),
        )
        else -> null
    }
}

/**
 * Schedules and cancels the persistent [InboxIndexingWorker] using AndroidX [WorkManager].
 * Never requests network constraints — runs 100% offline.
 */
@Singleton
class WorkManagerInboxIndexingScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
) : InboxIndexingScheduler {

    override fun enqueueOrResumeIndexing() {
        runCatching {
            val request = OneTimeWorkRequestBuilder<InboxIndexingWorker>()
                .setInputData(workDataOf(InboxIndexingWorker.KEY_MODE to InboxIndexingWorker.MODE_INDEX_AND_REINDEX))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                InboxIndexingWorker.UNIQUE_INDEX_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request,
            )
        }
    }

    override fun triggerTargetedReindex() {
        runCatching {
            val request = OneTimeWorkRequestBuilder<InboxIndexingWorker>()
                .setInputData(workDataOf(InboxIndexingWorker.KEY_MODE to InboxIndexingWorker.MODE_TARGETED_REINDEX))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                InboxIndexingWorker.UNIQUE_REINDEX_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }
    }

    override fun cancelIndexing() {
        runCatching {
            val manager = WorkManager.getInstance(context)
            manager.cancelUniqueWork(InboxIndexingWorker.UNIQUE_INDEX_WORK_NAME)
            manager.cancelUniqueWork(InboxIndexingWorker.UNIQUE_REINDEX_WORK_NAME)
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class PipelineBindingModule {
    @Binds
    @Singleton
    abstract fun bindInboxIndexingScheduler(
        impl: WorkManagerInboxIndexingScheduler,
    ): InboxIndexingScheduler
}
