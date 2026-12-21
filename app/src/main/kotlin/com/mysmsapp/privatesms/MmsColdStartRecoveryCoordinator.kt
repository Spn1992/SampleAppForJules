package com.mysmsapp.privatesms

import android.content.ContentUris
import android.provider.Telephony
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundMmsDownloadFailedEvent
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferJournal
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferKind
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferMetadata
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsFailedEvent
import kotlinx.coroutines.CancellationException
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
 * - Ensures [MmsStagedFilePruneScheduler] is armed for still-fresh in-flight transfers whose
 *   carrier `PendingIntent` may still arrive.
 * - Prunes orphaned staged PDU files older than [staleThresholdMs].
 */
@Singleton
class MmsColdStartRecoveryCoordinator
    @Inject
    constructor(
        private val transferJournal: MmsTransferJournal,
        private val stagingStore: MmsPduStagingStore,
        private val pruneScheduler: MmsStagedFilePruneScheduler,
        private val accessGuard: TelephonyAccessGuard,
        private val persistenceAdapter: MmsProviderPersistenceAdapter,
        private val lifecycleHooks: MmsTransferLifecycleHooks,
    ) {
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
                val canTouchProvider = runCatching { accessGuard.canAcceptInboundCustody() }.getOrDefault(false)

                for (entry in entries) {
                    if (entry.createdAtEpochMs <= cutoffEpochMs) {
                        val outcome = reconcileStaleEntry(entry, canTouchProvider, nowEpochMs)
                        reconciledOutbound += outcome.first
                        reconciledInbound += outcome.second
                    } else {
                        freshInFlight++
                    }
                }
                if (freshInFlight > 0) {
                    runCatching { pruneScheduler.scheduleOrphanPrune(maxAgeMillis = staleThresholdMs) }
                }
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

        private suspend fun reconcileStaleEntry(
            entry: MmsTransferMetadata,
            canTouchProvider: Boolean,
            nowEpochMs: Long,
        ): Pair<Int, Int> {
            runCatching { stagingStore.deleteSlot(entry.slotId) }
            var outboundCount = 0
            var inboundCount = 0

            if (canTouchProvider && entry.mmsId > 0L) {
                when (entry.kind) {
                    MmsTransferKind.OUTBOUND_SEND -> {
                        if (reconcileStaleOutbound(entry)) {
                            outboundCount++
                        }
                    }
                    MmsTransferKind.INBOUND_DOWNLOAD -> {
                        if (reconcileStaleInbound(entry, nowEpochMs)) {
                            inboundCount++
                        }
                    }
                    MmsTransferKind.OUTBOUND_ACK -> Unit
                }
            }
            runCatching { transferJournal.remove(entry.transferId) }
            return outboundCount to inboundCount
        }

        private suspend fun reconcileStaleOutbound(entry: MmsTransferMetadata): Boolean {
            val row = runCatching { persistenceAdapter.readTransferRowForCustody(entry.mmsId) }.getOrNull()
            val reconciled =
                runCatching {
                    persistenceAdapter.reconcileAbandonedTransfer(entry.mmsId, isOutbound = true)
                }.getOrDefault(false)
            if (reconciled) {
                val error = MmsErrorMapper.mapSmsManagerError(android.telephony.SmsManager.MMS_ERROR_UNSPECIFIED)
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
            }
            return reconciled
        }

        private suspend fun reconcileStaleInbound(
            entry: MmsTransferMetadata,
            nowEpochMs: Long,
        ): Boolean {
            val row = runCatching { persistenceAdapter.readTransferRowForCustody(entry.mmsId) }.getOrNull()
            val reconciled =
                runCatching {
                    persistenceAdapter.reconcileAbandonedTransfer(entry.mmsId, isOutbound = false)
                }.getOrDefault(false)
            if (reconciled) {
                val error = MmsErrorMapper.mapSmsManagerError(android.telephony.SmsManager.MMS_ERROR_UNSPECIFIED)
                val event =
                    InboundMmsDownloadFailedEvent(
                        mmsId = entry.mmsId,
                        mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, entry.mmsId),
                        subscriptionId = entry.subscriptionId,
                        threadId = row?.threadId?.takeIf { it > 0L },
                        senderAddress = row?.senderAddress,
                        subject = row?.subject,
                        error = error,
                        occurredAtEpochMs = nowEpochMs,
                    )
                runCatching { lifecycleHooks.onInboundMmsDownloadFailedSuspend(event) }
                    .onFailure { if (it is CancellationException) throw it }
            }
            return reconciled
        }
    }
