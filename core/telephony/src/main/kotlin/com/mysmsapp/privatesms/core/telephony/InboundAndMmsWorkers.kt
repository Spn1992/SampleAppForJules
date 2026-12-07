package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
interface TelephonyWorkersEntryPoint {
    fun accessGuard(): TelephonyAccessGuard
    fun inboundPduCoordinator(): InboundPduCoordinator
    fun outboundSmsCoordinator(): OutboundSmsCoordinator
}

/**
 * Background worker that replays uncommitted rows from `inbound_pdu_journal` into
 * `Telephony.Sms.Inbox.CONTENT_URI` / `Telephony.Mms.CONTENT_URI` after transient provider failures.
 */
class InboundJournalFlushWorker(
    appContext: Context,
    workerParams: WorkerParameters,
    private val coordinatorOverride: InboundPduCoordinator? = null,
    private val guardOverride: TelephonyAccessGuard? = null,
) : CoroutineWorker(appContext, workerParams) {

    constructor(
        appContext: Context,
        workerParams: WorkerParameters,
    ) : this(
        appContext = appContext,
        workerParams = workerParams,
        coordinatorOverride = null,
        guardOverride = null,
    )

    override suspend fun doWork(): Result {
        val entryPoint by lazy {
            EntryPointAccessors.fromApplication(applicationContext, TelephonyWorkersEntryPoint::class.java)
        }
        val guard = guardOverride ?: entryPoint.accessGuard()
        if (!guard.canAcceptInboundCarrierCustody()) {
            return Result.failure()
        }
        val coordinator = coordinatorOverride ?: entryPoint.inboundPduCoordinator()
        return if (coordinator.flushPendingJournalEntries()) {
            Result.success()
        } else {
            Result.retry()
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "privatesms_inbound_pdu_journal_flush"
    }
}

/**
 * Retryable background worker that executes `SmsManager.downloadMultimediaMessage` for pending
 * or offline MMS `NotificationInd` entries.
 */
class MmsDownloadWorker(
    appContext: Context,
    workerParams: WorkerParameters,
    private val coordinatorOverride: InboundPduCoordinator? = null,
    private val guardOverride: TelephonyAccessGuard? = null,
) : CoroutineWorker(appContext, workerParams) {

    constructor(
        appContext: Context,
        workerParams: WorkerParameters,
    ) : this(
        appContext = appContext,
        workerParams = workerParams,
        coordinatorOverride = null,
        guardOverride = null,
    )

    override suspend fun doWork(): Result {
        val mmsId = inputData.getLong(KEY_MMS_ID, -1L)
        if (mmsId <= 0L) return Result.failure()

        val entryPoint by lazy {
            EntryPointAccessors.fromApplication(applicationContext, TelephonyWorkersEntryPoint::class.java)
        }
        val guard = guardOverride ?: entryPoint.accessGuard()
        if (!guard.canAcceptInboundCarrierCustody()) {
            return Result.failure()
        }

        val contentLocation = inputData.getString(KEY_CONTENT_LOCATION)
        val subId = inputData.getInt(KEY_SUBSCRIPTION_ID, -1).takeIf { it >= 0 }
        val coordinator = coordinatorOverride ?: entryPoint.inboundPduCoordinator()

        return if (coordinator.retryMmsDownload(mmsId, contentLocation, subId)) {
            Result.success()
        } else {
            Result.retry()
        }
    }

    companion object {
        const val UNIQUE_WORK_PREFIX = "privatesms_mms_download_"
        const val KEY_MMS_ID = "mms_id"
        const val KEY_CONTENT_LOCATION = "content_location"
        const val KEY_SUBSCRIPTION_ID = "subscription_id"
    }
}

/**
 * Background worker that retries transient failures in `outbound_queue`.
 */
class OutboundQueueFlushWorker(
    appContext: Context,
    workerParams: WorkerParameters,
    private val coordinatorOverride: OutboundSmsCoordinator? = null,
    private val guardOverride: TelephonyAccessGuard? = null,
) : CoroutineWorker(appContext, workerParams) {

    constructor(
        appContext: Context,
        workerParams: WorkerParameters,
    ) : this(
        appContext = appContext,
        workerParams = workerParams,
        coordinatorOverride = null,
        guardOverride = null,
    )

    override suspend fun doWork(): Result {
        val entryPoint by lazy {
            EntryPointAccessors.fromApplication(applicationContext, TelephonyWorkersEntryPoint::class.java)
        }
        val guard = guardOverride ?: entryPoint.accessGuard()
        if (!guard.canAcceptInboundCarrierCustody()) {
            return Result.failure()
        }
        val coordinator = coordinatorOverride ?: entryPoint.outboundSmsCoordinator()
        return if (coordinator.flushQueuedEntries()) {
            Result.success()
        } else {
            Result.retry()
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "privatesms_outbound_queue_flush"
    }
}
