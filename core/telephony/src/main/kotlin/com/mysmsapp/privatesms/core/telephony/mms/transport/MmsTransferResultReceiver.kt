package com.mysmsapp.privatesms.core.telephony.mms.transport

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.SmsManager
import com.mysmsapp.privatesms.core.telephony.manifest.TelephonyReceiverEntryPoint
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.internal.GeneratedComponentManagerHolder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Non-exported package-private [BroadcastReceiver] receiving `PendingIntent` completion
 * callbacks from [SmsManager.sendMultimediaMessage] and [SmsManager.downloadMultimediaMessage].
 */
class MmsTransferResultReceiver(
    private val asyncDispatcher: CoroutineDispatcher? = null,
) : BroadcastReceiver() {
    constructor() : this(asyncDispatcher = null)

    var coordinator: MmsTransportCoordinator? = null

    @Volatile
    internal var lastAsyncJob: Job? = null
        private set

    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        if (intent == null) return
        val action = intent.action
        if (action != ACTION_MMS_SENT && action != ACTION_MMS_DOWNLOADED) return
        val transferId =
            intent.getStringExtra(EXTRA_TRANSFER_ID)
                ?: intent.data?.lastPathSegment
                ?: return
        val responseData = intent.getByteArrayExtra(SmsManager.EXTRA_MMS_DATA)
        val httpStatus = intent.getIntExtra(SmsManager.EXTRA_MMS_HTTP_STATUS, 0)
        val transferMetadata = extractTransferMetadata(intent, transferId)
        val capturedResultCode = resultCode
        val dispatcher = asyncDispatcher ?: testDispatcherOverride ?: Dispatchers.IO
        val appContext = context.applicationContext ?: context
        val pendingResult = goAsync()

        val job =
            CoroutineScope(SupervisorJob() + dispatcher + receiverExceptionHandler).launch {
                try {
                    val resolvedCoordinator = resolveCoordinator(appContext) ?: return@launch
                    if (transferMetadata != null) {
                        resolvedCoordinator.onPendingIntentResult(
                            transferId = transferId,
                            resultCode = capturedResultCode,
                            responseData = responseData,
                            httpStatusCode = httpStatus,
                            transferMetadata = transferMetadata,
                        )
                    } else {
                        resolvedCoordinator.onPendingIntentResult(
                            transferId = transferId,
                            resultCode = capturedResultCode,
                            responseData = responseData,
                            httpStatusCode = httpStatus,
                        )
                    }
                } finally {
                    pendingResult?.finish()
                }
            }
        lastAsyncJob = job
        lastDispatchedJob = job
    }

    private fun extractTransferMetadata(
        intent: Intent,
        transferId: String,
    ): MmsTransferMetadata? {
        val rawKind = intent.getStringExtra(EXTRA_TRANSFER_KIND) ?: return null
        val kind = runCatching { MmsTransferKind.valueOf(rawKind) }.getOrNull() ?: return null
        val slotId = intent.getStringExtra(EXTRA_SLOT_ID)?.takeIf { it.isNotBlank() } ?: return null
        val mmsId = intent.getLongExtra(EXTRA_MMS_ID, 0L)
        val subscriptionId =
            intent.getIntExtra(
                EXTRA_SUBSCRIPTION_ID,
                android.telephony.SubscriptionManager.DEFAULT_SUBSCRIPTION_ID,
            )
        val sendAckOnDownload = intent.getBooleanExtra(EXTRA_SEND_ACK_ON_DOWNLOAD, false)
        return MmsTransferMetadata(
            transferId = transferId,
            kind = kind,
            slotId = slotId,
            mmsId = mmsId,
            subscriptionId = subscriptionId,
            sendAckOnDownload = sendAckOnDownload,
        )
    }

    private fun resolveCoordinator(context: Context): MmsTransportCoordinator? {
        coordinator?.let { return it }
        testCoordinatorOverride?.let { return it }
        val app = context.applicationContext
        if (app is GeneratedComponentManagerHolder) {
            return EntryPointAccessors
                .fromApplication(app, TelephonyReceiverEntryPoint::class.java)
                .mmsTransportCoordinator()
        }
        return null
    }

    companion object {
        const val ACTION_MMS_SENT: String = "com.mysmsapp.privatesms.core.telephony.ACTION_MMS_SENT"
        const val ACTION_MMS_DOWNLOADED: String = "com.mysmsapp.privatesms.core.telephony.ACTION_MMS_DOWNLOADED"
        const val EXTRA_TRANSFER_ID: String = "extra_mms_transfer_id"
        const val EXTRA_TRANSFER_KIND: String = "extra_mms_transfer_kind"
        const val EXTRA_SLOT_ID: String = "extra_mms_slot_id"
        const val EXTRA_MMS_ID: String = "extra_mms_row_id"
        const val EXTRA_SUBSCRIPTION_ID: String = "extra_mms_subscription_id"
        const val EXTRA_SEND_ACK_ON_DOWNLOAD: String = "extra_mms_send_ack_on_download"

        @Volatile
        internal var testCoordinatorOverride: MmsTransportCoordinator? = null

        @Volatile
        internal var testDispatcherOverride: CoroutineDispatcher? = null

        @Volatile
        internal var lastDispatchedJob: Job? = null
            private set

        private val receiverExceptionHandler = CoroutineExceptionHandler { _, _ -> }
    }
}
