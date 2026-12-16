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
        val resolvedCoordinator = resolveCoordinator(context) ?: return

        val responseData = intent.getByteArrayExtra(SmsManager.EXTRA_MMS_DATA)
        val httpStatus = intent.getIntExtra(SmsManager.EXTRA_MMS_HTTP_STATUS, 0)
        val capturedResultCode = resultCode
        val dispatcher = asyncDispatcher ?: testDispatcherOverride ?: Dispatchers.IO
        val pendingResult = goAsync()

        val job =
            CoroutineScope(SupervisorJob() + dispatcher + receiverExceptionHandler).launch {
                try {
                    resolvedCoordinator.onPendingIntentResult(
                        transferId = transferId,
                        resultCode = capturedResultCode,
                        responseData = responseData,
                        httpStatusCode = httpStatus,
                    )
                } finally {
                    pendingResult?.finish()
                }
            }
        lastAsyncJob = job
        lastDispatchedJob = job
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
