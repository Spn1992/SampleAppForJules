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
import com.mysmsapp.privatesms.core.telephony.AndroidActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyReceiverFallbackFactory
import com.mysmsapp.privatesms.core.telephony.manifest.TelephonyReceiverEntryPoint
import com.mysmsapp.privatesms.core.telephony.mms.persistence.AndroidMmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferJournal
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferKind
import com.mysmsapp.privatesms.core.telephony.mms.transport.SharedPreferencesMmsTransferJournal
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.internal.GeneratedComponentManagerHolder
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Offline-safe [CoroutineWorker] that sweeps orphaned staged MMS PDU files from
 * `cacheDir/mms_pdu_staging/` and reconciles stale/abandoned in-flight MMS transfers
 * if a carrier `PendingIntent` never returned or the process died mid-transfer.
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
            val nowMs = testClockEpochMsOverride?.invoke() ?: System.currentTimeMillis()
            val store = MmsPduStagingStore(applicationContext)
            val journal = testTransferJournalOverride ?: SharedPreferencesMmsTransferJournal(applicationContext)
            val reconciled = reconcileStaleTransfers(store, journal, maxAgeMs, nowMs)
            val pruned = store.pruneOrphanedFiles(maxAgeMillis = maxAgeMs, nowEpochMs = nowMs)
            Result.success(
                workDataOf(
                    KEY_PRUNED_COUNT to pruned,
                    KEY_RECONCILED_COUNT to reconciled,
                ),
            )
        }.getOrElse {
            Result.retry()
        }
    }

    private fun reconcileStaleTransfers(
        store: MmsPduStagingStore,
        journal: MmsTransferJournal,
        maxAgeMs: Long,
        nowMs: Long,
    ): Int {
        val staleEntries = journal.listOlderThan(cutoffEpochMs = nowMs - maxAgeMs)
        if (staleEntries.isEmpty()) return 0

        val (accessGuard, persistenceAdapter) = resolvePersistenceDependencies()
        val canTouchProvider = runCatching { accessGuard.canAcceptInboundCustody() }.getOrDefault(false)
        var reconciledCount = 0

        for (entry in staleEntries) {
            store.deleteSlot(entry.slotId)
            if (canTouchProvider && entry.mmsId > 0L) {
                val updated =
                    runCatching {
                        when (entry.kind) {
                            MmsTransferKind.OUTBOUND_SEND ->
                                persistenceAdapter.reconcileAbandonedTransfer(entry.mmsId, isOutbound = true)
                            MmsTransferKind.INBOUND_DOWNLOAD ->
                                persistenceAdapter.reconcileAbandonedTransfer(entry.mmsId, isOutbound = false)
                            MmsTransferKind.OUTBOUND_ACK -> false
                        }
                    }.getOrDefault(false)
                if (updated) {
                    reconciledCount++
                }
            }
            journal.remove(entry.transferId)
        }
        return reconciledCount
    }

    private fun resolvePersistenceDependencies(): Pair<TelephonyAccessGuard, MmsProviderPersistenceAdapter> {
        val overrideGuard = testAccessGuardOverride
        val overrideAdapter = testPersistenceAdapterOverride
        if (overrideGuard != null && overrideAdapter != null) {
            return overrideGuard to overrideAdapter
        }
        val app = applicationContext
        if (app is GeneratedComponentManagerHolder) {
            val ep = EntryPointAccessors.fromApplication(app, TelephonyReceiverEntryPoint::class.java)
            return (overrideGuard ?: ep.accessGuard()) to (overrideAdapter ?: ep.mmsProviderPersistenceAdapter())
        }
        val fallbackGuard = overrideGuard ?: TelephonyReceiverFallbackFactory.create(app).accessGuard
        val fallbackAdapter =
            overrideAdapter ?: AndroidMmsProviderPersistenceAdapter(
                context = app,
                accessGuard = fallbackGuard,
                activeSimProvider = AndroidActiveSimProvider(app),
            )
        return fallbackGuard to fallbackAdapter
    }

    companion object {
        const val UNIQUE_WORK_NAME: String = "privatesms_mms_staged_pdu_prune"
        const val KEY_MAX_AGE_MS: String = "max_age_ms"
        const val KEY_PRUNED_COUNT: String = "pruned_count"
        const val KEY_RECONCILED_COUNT: String = "reconciled_count"
        const val DEFAULT_INITIAL_DELAY_MINUTES: Long = 35L

        @Volatile
        internal var testAccessGuardOverride: TelephonyAccessGuard? = null

        @Volatile
        internal var testPersistenceAdapterOverride: MmsProviderPersistenceAdapter? = null

        @Volatile
        internal var testTransferJournalOverride: MmsTransferJournal? = null

        @Volatile
        internal var testClockEpochMsOverride: (() -> Long)? = null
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
