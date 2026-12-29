package com.mysmsapp.privatesms.core.telephony.mms.staging

import android.content.ContentUris
import android.provider.Telephony
import android.telephony.SmsManager
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsTrackerStore
import com.mysmsapp.privatesms.core.telephony.custody.VaultMmsUriContract
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundMmsDownloadFailedEvent
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferJournal
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferKind
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferMetadata
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsFailedEvent
import kotlinx.coroutines.CancellationException

/**
 * Counts of stale MMS transfers reconciled by [MmsStaleTransferReconciler].
 */
data class MmsStaleReconciliationSummary(
    val reconciledOutboundCount: Int = 0,
    val reconciledInboundCount: Int = 0,
) {
    val totalReconciledCount: Int
        get() = reconciledOutboundCount + reconciledInboundCount
}

/**
 * Controls how [MmsStaleTransferReconciler] handles storage failures during staging-slot deletion
 * and journal entry removal.
 */
enum class MmsStaleStorageErrorPolicy {
    /**
     * Best-effort cleanup used during cold-start recovery: swallows non-cancellation storage
     * failures so startup never crashes.
     */
    BEST_EFFORT,

    /**
     * Strict propagation used by background WorkManager pruning: propagates storage failures so
     * the worker can return `Result.retry()`.
     */
    PROPAGATE,
}

/**
 * Shared stale MMS transfer reconciliation engine used by both cold-start recovery and background
 * WorkManager pruning.
 *
 * Preserves a single authoritative per-entry order:
 * 1. Delete the staged PDU slot.
 * 2. Immediately remove journal entries that do not require reconciliation
 *    (`mmsId <= 0L` or [MmsTransferKind.OUTBOUND_ACK]).
 * 3. For [MmsTransferKind.VAULT_OUTBOUND_SEND], reconcile the SQLCipher `archived_mms_pdu` row
 *    from `MESSAGE_BOX_OUTBOX` to `MESSAGE_BOX_FAILED` without gating on `ROLE_SMS` custody or
 *    invoking public [MmsTransferLifecycleHooks], retaining the journal entry if vault storage is
 *    unavailable or fails.
 * 4. Gate provider mutations on [TelephonyAccessGuard.canAcceptInboundCustody] and retain
 *    provider-backed journal entries while default-SMS custody is absent.
 * 5. Reconcile abandoned outbound/inbound rows in `Telephony.Mms`, map the unspecified carrier
 *    error, invoke suspend [MmsTransferLifecycleHooks], and remove the journal entry unless
 *    reconciliation failed.
 */
@Suppress("LongParameterList")
class MmsStaleTransferReconciler internal constructor(
    private val transferJournal: MmsTransferJournal,
    private val deleteStagedSlot: (String) -> Unit,
    private val accessGuard: TelephonyAccessGuard,
    private val persistenceAdapter: MmsProviderPersistenceAdapter,
    private val lifecycleHooks: MmsTransferLifecycleHooks,
    private val vaultTrashDaoProvider: (() -> VaultTrashDao?)? = null,
    private val trackerStore: OutboundSmsTrackerStore? = null,
) {
    constructor(
        transferJournal: MmsTransferJournal,
        stagingStore: MmsPduStagingStore,
        accessGuard: TelephonyAccessGuard,
        persistenceAdapter: MmsProviderPersistenceAdapter,
        lifecycleHooks: MmsTransferLifecycleHooks,
        vaultTrashDaoProvider: (() -> VaultTrashDao?)? = null,
        trackerStore: OutboundSmsTrackerStore? = null,
    ) : this(
        transferJournal = transferJournal,
        deleteStagedSlot = { slotId -> stagingStore.deleteSlot(slotId) },
        accessGuard = accessGuard,
        persistenceAdapter = persistenceAdapter,
        lifecycleHooks = lifecycleHooks,
        vaultTrashDaoProvider = vaultTrashDaoProvider,
        trackerStore = trackerStore,
    )

    private enum class StaleReconciliationResult {
        RECONCILED,
        ALREADY_RESOLVED,
        SKIPPED_NO_CUSTODY,
        FAILED,
    }

    suspend fun reconcileStaleEntries(
        staleEntries: List<MmsTransferMetadata>,
        nowEpochMs: Long,
        storageErrorPolicy: MmsStaleStorageErrorPolicy,
    ): MmsStaleReconciliationSummary {
        if (staleEntries.isEmpty()) {
            return MmsStaleReconciliationSummary()
        }

        val canTouchProvider =
            runCatching { accessGuard.canAcceptInboundCustody() }
                .onFailure { if (it is CancellationException) throw it }
                .getOrDefault(false)

        var reconciledOutbound = 0
        var reconciledInbound = 0

        for (entry in staleEntries) {
            val outcome = reconcileStaleEntry(entry, canTouchProvider, nowEpochMs, storageErrorPolicy)
            if (outcome == StaleReconciliationResult.RECONCILED) {
                when (entry.kind) {
                    MmsTransferKind.OUTBOUND_SEND,
                    MmsTransferKind.VAULT_OUTBOUND_SEND,
                    -> reconciledOutbound++
                    MmsTransferKind.INBOUND_DOWNLOAD -> reconciledInbound++
                    MmsTransferKind.OUTBOUND_ACK -> Unit
                }
            }
        }

        return MmsStaleReconciliationSummary(
            reconciledOutboundCount = reconciledOutbound,
            reconciledInboundCount = reconciledInbound,
        )
    }

    private suspend fun reconcileStaleEntry(
        entry: MmsTransferMetadata,
        canTouchProvider: Boolean,
        nowEpochMs: Long,
        storageErrorPolicy: MmsStaleStorageErrorPolicy,
    ): StaleReconciliationResult {
        executeStorageAction(storageErrorPolicy) { deleteStagedSlot(entry.slotId) }

        if (entry.mmsId <= 0L || entry.kind == MmsTransferKind.OUTBOUND_ACK) {
            executeStorageAction(storageErrorPolicy) { transferJournal.remove(entry.transferId) }
            return StaleReconciliationResult.ALREADY_RESOLVED
        }

        if (entry.kind == MmsTransferKind.VAULT_OUTBOUND_SEND) {
            val outcome = reconcileVaultOutboundTransfer(entry = entry, nowEpochMs = nowEpochMs)
            if (outcome != StaleReconciliationResult.FAILED) {
                executeStorageAction(storageErrorPolicy) { transferJournal.remove(entry.transferId) }
            }
            return outcome
        }

        if (!canTouchProvider) {
            return StaleReconciliationResult.SKIPPED_NO_CUSTODY
        }

        val outcome =
            when (entry.kind) {
                MmsTransferKind.OUTBOUND_SEND ->
                    reconcileProviderTransfer(
                        entry = entry,
                        isOutbound = true,
                        nowEpochMs = nowEpochMs,
                    )
                MmsTransferKind.INBOUND_DOWNLOAD ->
                    reconcileProviderTransfer(
                        entry = entry,
                        isOutbound = false,
                        nowEpochMs = nowEpochMs,
                    )
                MmsTransferKind.OUTBOUND_ACK,
                MmsTransferKind.VAULT_OUTBOUND_SEND,
                -> StaleReconciliationResult.ALREADY_RESOLVED
            }
        if (outcome != StaleReconciliationResult.FAILED) {
            executeStorageAction(storageErrorPolicy) { transferJournal.remove(entry.transferId) }
        }
        return outcome
    }

    private suspend fun reconcileVaultOutboundTransfer(
        entry: MmsTransferMetadata,
        nowEpochMs: Long,
    ): StaleReconciliationResult {
        val dao =
            runCatching { vaultTrashDaoProvider?.invoke() }
                .onFailure { if (it is CancellationException) throw it }
                .getOrElse { return StaleReconciliationResult.FAILED }
                ?: return StaleReconciliationResult.FAILED
        val reconcileResult =
            runCatching {
                dao.reconcileAbandonedVaultOutboundMms(
                    messageMetaId = entry.mmsId,
                    updatedAtMillis = nowEpochMs,
                )
            }.onFailure { if (it is CancellationException) throw it }
        if (reconcileResult.isFailure) {
            return StaleReconciliationResult.FAILED
        }
        return if (reconcileResult.getOrDefault(false)) {
            if (entry.mmsId > 0L) {
                val interruptedError = MmsErrorMapper.mapSmsManagerError(SmsManager.MMS_ERROR_IO_ERROR)
                runCatching {
                    trackerStore?.saveMmsSendFailure(
                        VaultMmsUriContract.buildUri(entry.mmsId).toString(),
                        interruptedError,
                    )
                }.onFailure { if (it is CancellationException) throw it }
            }
            StaleReconciliationResult.RECONCILED
        } else {
            StaleReconciliationResult.ALREADY_RESOLVED
        }
    }

    private suspend fun reconcileProviderTransfer(
        entry: MmsTransferMetadata,
        isOutbound: Boolean,
        nowEpochMs: Long,
    ): StaleReconciliationResult {
        val row =
            runCatching { persistenceAdapter.readTransferRowForCustody(entry.mmsId) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
        val reconcileResult =
            runCatching {
                persistenceAdapter.reconcileAbandonedTransfer(entry.mmsId, isOutbound = isOutbound)
            }.onFailure { if (it is CancellationException) throw it }
        if (reconcileResult.isFailure) {
            return StaleReconciliationResult.FAILED
        }
        if (!reconcileResult.getOrDefault(false)) {
            return StaleReconciliationResult.ALREADY_RESOLVED
        }

        val error = MmsErrorMapper.mapSmsManagerError(SmsManager.MMS_ERROR_UNSPECIFIED)
        val mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, entry.mmsId)
        runCatching {
            if (isOutbound) {
                lifecycleHooks.onOutboundMmsFailedSuspend(
                    OutboundMmsFailedEvent(
                        mmsId = entry.mmsId,
                        mmsUri = mmsUri,
                        subscriptionId = entry.subscriptionId,
                        recipientSummary = row?.recipientAddresses?.joinToString(", ").orEmpty(),
                        error = error,
                    ),
                )
            } else {
                lifecycleHooks.onInboundMmsDownloadFailedSuspend(
                    InboundMmsDownloadFailedEvent(
                        mmsId = entry.mmsId,
                        mmsUri = mmsUri,
                        subscriptionId = entry.subscriptionId,
                        threadId = row?.threadId?.takeIf { it > 0L },
                        senderAddress = row?.senderAddress,
                        subject = row?.subject,
                        error = error,
                        occurredAtEpochMs = nowEpochMs,
                    ),
                )
            }
        }.onFailure { if (it is CancellationException) throw it }
        return StaleReconciliationResult.RECONCILED
    }

    private inline fun executeStorageAction(
        storageErrorPolicy: MmsStaleStorageErrorPolicy,
        action: () -> Unit,
    ) {
        when (storageErrorPolicy) {
            MmsStaleStorageErrorPolicy.BEST_EFFORT ->
                runCatching(action).onFailure { if (it is CancellationException) throw it }
            MmsStaleStorageErrorPolicy.PROPAGATE -> action()
        }
    }
}
