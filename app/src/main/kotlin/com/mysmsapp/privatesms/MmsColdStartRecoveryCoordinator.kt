package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsTrackerStore
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachmentStore
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStaleStorageErrorPolicy
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStaleTransferReconciler
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferJournal
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferLifecycleHooks
import javax.inject.Inject
import javax.inject.Singleton

data class MmsColdStartRecoveryReport(
    val reconciledOutboundCount: Int,
    val reconciledInboundCount: Int,
    val rescheduledInFlightCount: Int,
    val prunedOrphanFilesCount: Int,
)

/**
 * Cold-start recovery coordinator for interrupted MMS transfers persisted in [MmsTransferJournal].
 *
 * Runs off the main thread during `PrivateSmsApplication.onCreate` and `ACTION_USER_UNLOCKED`:
 * - Reconciles stale/abandoned outbound sends and inbound downloads in `Telephony.Mms` and
 *   invokes [MmsTransferLifecycleHooks] so persistent failure alerts and inbox refreshes fire.
 * - Reconciles stale/abandoned Private Vault outbound sends in SQLCipher (`archived_mms_pdu`)
 *   without invoking public failure notifications.
 * - Ensures [MmsStagedFilePruneScheduler] is armed for still-fresh in-flight transfers whose
 *   carrier `PendingIntent` may still arrive.
 * - Prunes orphaned staged PDU files older than [staleThresholdMs].
 */
@Singleton
@Suppress("LongParameterList")
class MmsColdStartRecoveryCoordinator(
    private val transferJournal: MmsTransferJournal,
    private val stagingStore: MmsPduStagingStore,
    private val pruneScheduler: MmsStagedFilePruneScheduler,
    private val accessGuard: TelephonyAccessGuard,
    private val persistenceAdapter: MmsProviderPersistenceAdapter,
    private val lifecycleHooks: MmsTransferLifecycleHooks,
    private val vaultTrashDaoProvider: (() -> VaultTrashDao?)? = null,
    private val trackerStore: OutboundSmsTrackerStore? = null,
    private val draftMmsAttachmentStore: DraftMmsAttachmentStore? = null,
) {
    @Inject
    constructor(
        transferJournal: MmsTransferJournal,
        stagingStore: MmsPduStagingStore,
        pruneScheduler: MmsStagedFilePruneScheduler,
        accessGuard: TelephonyAccessGuard,
        persistenceAdapter: MmsProviderPersistenceAdapter,
        lifecycleHooks: MmsTransferLifecycleHooks,
        vaultTrashDaoLazy: dagger.Lazy<VaultTrashDao>,
        trackerStore: OutboundSmsTrackerStore,
        draftMmsAttachmentStore: DraftMmsAttachmentStore,
    ) : this(
        transferJournal = transferJournal,
        stagingStore = stagingStore,
        pruneScheduler = pruneScheduler,
        accessGuard = accessGuard,
        persistenceAdapter = persistenceAdapter,
        lifecycleHooks = lifecycleHooks,
        vaultTrashDaoProvider = { vaultTrashDaoLazy.get() },
        trackerStore = trackerStore,
        draftMmsAttachmentStore = draftMmsAttachmentStore,
    )

    private val staleTransferReconciler =
        MmsStaleTransferReconciler(
            transferJournal = transferJournal,
            stagingStore = stagingStore,
            accessGuard = accessGuard,
            persistenceAdapter = persistenceAdapter,
            lifecycleHooks = lifecycleHooks,
            vaultTrashDaoProvider = vaultTrashDaoProvider,
            trackerStore = trackerStore,
        )

    suspend fun recoverInterruptedTransfersIfNeeded(
        nowEpochMs: Long = System.currentTimeMillis(),
        staleThresholdMs: Long = MmsPduStagingStore.DEFAULT_ORPHAN_MAX_AGE_MS,
    ): MmsColdStartRecoveryReport {
        val entries = runCatching { transferJournal.listAll() }.getOrDefault(emptyList())
        var reconciledOutbound = 0
        var reconciledInbound = 0
        var freshInFlight = 0

        if (entries.isNotEmpty()) {
            val cutoffEpochMs = nowEpochMs - staleThresholdMs.coerceAtLeast(0L)
            val (staleEntries, freshEntries) = entries.partition { it.createdAtEpochMs <= cutoffEpochMs }
            freshInFlight = freshEntries.size
            if (staleEntries.isNotEmpty()) {
                val summary =
                    staleTransferReconciler.reconcileStaleEntries(
                        staleEntries = staleEntries,
                        nowEpochMs = nowEpochMs,
                        storageErrorPolicy = MmsStaleStorageErrorPolicy.BEST_EFFORT,
                    )
                reconciledOutbound = summary.reconciledOutboundCount
                reconciledInbound = summary.reconciledInboundCount
            }
        }

        val hasStagedDraftFiles =
            runCatching { draftMmsAttachmentStore?.hasStagedFiles() == true }.getOrDefault(false)
        if (freshInFlight > 0 || hasStagedDraftFiles) {
            runCatching { pruneScheduler.scheduleOrphanPrune(maxAgeMillis = staleThresholdMs) }
        }

        val prunedOrphans =
            runCatching {
                stagingStore.pruneOrphanedFiles(
                    maxAgeMillis = staleThresholdMs,
                    nowEpochMs = nowEpochMs,
                )
            }.getOrDefault(0)

        return MmsColdStartRecoveryReport(
            reconciledOutboundCount = reconciledOutbound,
            reconciledInboundCount = reconciledInbound,
            rescheduledInFlightCount = freshInFlight,
            prunedOrphanFilesCount = prunedOrphans,
        )
    }
}
