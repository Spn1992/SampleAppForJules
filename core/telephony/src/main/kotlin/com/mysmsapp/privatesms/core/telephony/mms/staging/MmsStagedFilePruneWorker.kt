package com.mysmsapp.privatesms.core.telephony.mms.staging

import android.content.ContentUris
import android.content.Context
import android.provider.Telephony
import android.telephony.SmsManager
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
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.persistence.AndroidMmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundMmsDownloadFailedEvent
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferJournal
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferKind
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferMetadata
import com.mysmsapp.privatesms.core.telephony.mms.transport.NoOpMmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsFailedEvent
import com.mysmsapp.privatesms.core.telephony.mms.transport.SharedPreferencesMmsTransferJournal
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.internal.GeneratedComponentManagerHolder
import kotlinx.coroutines.CancellationException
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
    private data class PersistenceDependencies(
        val accessGuard: TelephonyAccessGuard,
        val persistenceAdapter: MmsProviderPersistenceAdapter,
        val lifecycleHooks: MmsTransferLifecycleHooks,
    )

    private enum class StaleReconciliationResult {
        RECONCILED,
        ALREADY_RESOLVED,
        FAILED,
    }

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
        }.getOrElse { throwable ->
            if (throwable is CancellationException) {
                throw throwable
            }
            Result.retry()
        }
    }

    private suspend fun reconcileStaleTransfers(
        store: MmsPduStagingStore,
        journal: MmsTransferJournal,
        maxAgeMs: Long,
        nowMs: Long,
    ): Int {
        val staleEntries = journal.listOlderThan(cutoffEpochMs = nowMs - maxAgeMs)
        if (staleEntries.isEmpty()) return 0

        val dependencies = resolvePersistenceDependencies()
        val canTouchProvider = runCatching { dependencies.accessGuard.canAcceptInboundCustody() }.getOrDefault(false)
        var reconciledCount = 0

        for (entry in staleEntries) {
            store.deleteSlot(entry.slotId)
            val requiresProviderReconciliation =
                entry.mmsId > 0L && entry.kind != MmsTransferKind.OUTBOUND_ACK
            if (!requiresProviderReconciliation) {
                journal.remove(entry.transferId)
                continue
            }
            if (!canTouchProvider) {
                continue
            }

            val outcome =
                when (entry.kind) {
                    MmsTransferKind.OUTBOUND_SEND ->
                        reconcileStaleOutbound(
                            entry = entry,
                            persistenceAdapter = dependencies.persistenceAdapter,
                            lifecycleHooks = dependencies.lifecycleHooks,
                        )
                    MmsTransferKind.INBOUND_DOWNLOAD ->
                        reconcileStaleInbound(
                            entry = entry,
                            nowMs = nowMs,
                            persistenceAdapter = dependencies.persistenceAdapter,
                            lifecycleHooks = dependencies.lifecycleHooks,
                        )
                    MmsTransferKind.OUTBOUND_ACK -> StaleReconciliationResult.ALREADY_RESOLVED
                }
            if (outcome == StaleReconciliationResult.RECONCILED) {
                reconciledCount++
            }
            if (outcome != StaleReconciliationResult.FAILED) {
                journal.remove(entry.transferId)
            }
        }
        return reconciledCount
    }

    private suspend fun reconcileStaleOutbound(
        entry: MmsTransferMetadata,
        persistenceAdapter: MmsProviderPersistenceAdapter,
        lifecycleHooks: MmsTransferLifecycleHooks,
    ): StaleReconciliationResult {
        val row =
            runCatching { persistenceAdapter.readTransferRowForCustody(entry.mmsId) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
        val reconcileResult =
            runCatching {
                persistenceAdapter.reconcileAbandonedTransfer(entry.mmsId, isOutbound = true)
            }.onFailure { if (it is CancellationException) throw it }
        if (reconcileResult.isFailure) {
            return StaleReconciliationResult.FAILED
        }
        if (!reconcileResult.getOrDefault(false)) {
            return StaleReconciliationResult.ALREADY_RESOLVED
        }

        val error = MmsErrorMapper.mapSmsManagerError(SmsManager.MMS_ERROR_UNSPECIFIED)
        val event =
            OutboundMmsFailedEvent(
                mmsId = entry.mmsId,
                mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, entry.mmsId),
                subscriptionId = entry.subscriptionId,
                recipientSummary = row?.recipientAddresses?.joinToString(", ").orEmpty(),
                error = error,
            )
        runCatching { lifecycleHooks.onOutboundMmsFailedSuspend(event) }
            .onFailure { if (it is CancellationException) throw it }
        return StaleReconciliationResult.RECONCILED
    }

    private suspend fun reconcileStaleInbound(
        entry: MmsTransferMetadata,
        nowMs: Long,
        persistenceAdapter: MmsProviderPersistenceAdapter,
        lifecycleHooks: MmsTransferLifecycleHooks,
    ): StaleReconciliationResult {
        val row =
            runCatching { persistenceAdapter.readTransferRowForCustody(entry.mmsId) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
        val reconcileResult =
            runCatching {
                persistenceAdapter.reconcileAbandonedTransfer(entry.mmsId, isOutbound = false)
            }.onFailure { if (it is CancellationException) throw it }
        if (reconcileResult.isFailure) {
            return StaleReconciliationResult.FAILED
        }
        if (!reconcileResult.getOrDefault(false)) {
            return StaleReconciliationResult.ALREADY_RESOLVED
        }

        val error = MmsErrorMapper.mapSmsManagerError(SmsManager.MMS_ERROR_UNSPECIFIED)
        val event =
            InboundMmsDownloadFailedEvent(
                mmsId = entry.mmsId,
                mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, entry.mmsId),
                subscriptionId = entry.subscriptionId,
                threadId = row?.threadId?.takeIf { it > 0L },
                senderAddress = row?.senderAddress,
                subject = row?.subject,
                error = error,
                occurredAtEpochMs = nowMs,
            )
        runCatching { lifecycleHooks.onInboundMmsDownloadFailedSuspend(event) }
            .onFailure { if (it is CancellationException) throw it }
        return StaleReconciliationResult.RECONCILED
    }

    private fun resolvePersistenceDependencies(): PersistenceDependencies {
        val overrideGuard = testAccessGuardOverride
        val overrideAdapter = testPersistenceAdapterOverride
        val overrideHooks = testLifecycleHooksOverride
        if (overrideGuard != null && overrideAdapter != null && overrideHooks != null) {
            return PersistenceDependencies(
                accessGuard = overrideGuard,
                persistenceAdapter = overrideAdapter,
                lifecycleHooks = overrideHooks,
            )
        }
        val app = applicationContext
        if (app is GeneratedComponentManagerHolder) {
            val ep = EntryPointAccessors.fromApplication(app, TelephonyReceiverEntryPoint::class.java)
            return PersistenceDependencies(
                accessGuard = overrideGuard ?: ep.accessGuard(),
                persistenceAdapter = overrideAdapter ?: ep.mmsProviderPersistenceAdapter(),
                lifecycleHooks = overrideHooks ?: ep.mmsTransferLifecycleHooks(),
            )
        }
        val fallbackGuard = overrideGuard ?: TelephonyReceiverFallbackFactory.create(app).accessGuard
        val fallbackAdapter =
            overrideAdapter ?: AndroidMmsProviderPersistenceAdapter(
                context = app,
                accessGuard = fallbackGuard,
                activeSimProvider = AndroidActiveSimProvider(app),
            )
        val fallbackHooks = overrideHooks ?: NoOpMmsTransferLifecycleHooks
        return PersistenceDependencies(
            accessGuard = fallbackGuard,
            persistenceAdapter = fallbackAdapter,
            lifecycleHooks = fallbackHooks,
        )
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
        internal var testLifecycleHooksOverride: MmsTransferLifecycleHooks? = null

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
