package com.mysmsapp.privatesms.core.telephony.manifest

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.provider.Telephony
import android.telephony.TelephonyManager
import com.mysmsapp.privatesms.core.telephony.InboundPduCoordinator
import com.mysmsapp.privatesms.core.telephony.OutboundSmsCoordinator
import com.mysmsapp.privatesms.core.telephony.SmsIntentPayloadParser
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyWorkersEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Required default-SMS `SMS_DELIVER` receiver (`SPEC.md` Section 4.1).
 *
 * Journals raw carrier PDUs into SQLCipher (`inbound_pdu_journal`) inside [goAsync]
 * before acknowledging completion, writes to `Telephony.Sms.Inbox.CONTENT_URI`, purges
 * raw PDU bytes upon commit, and schedules retry workers on transient provider errors.
 */
class SmsDeliverReceiver : BroadcastReceiver() {
    var accessGuardOverride: TelephonyAccessGuard? = null
    var inboundPduCoordinatorOverride: InboundPduCoordinator? = null
    var dispatcherOverride: CoroutineDispatcher? = null
    var lastAsyncJob: Job? = null

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return

        val entryPoint by lazy {
            runCatching {
                EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    TelephonyWorkersEntryPoint::class.java,
                )
            }.getOrNull()
        }
        val guard = accessGuardOverride ?: entryPoint?.accessGuard() ?: return
        if (!guard.canAcceptInboundCarrierCustody()) return
        val coordinator = inboundPduCoordinatorOverride ?: entryPoint?.inboundPduCoordinator() ?: return

        val pendingResult = goAsync()
        val dispatcher = dispatcherOverride ?: Dispatchers.IO
        lastAsyncJob = CoroutineScope(SupervisorJob() + dispatcher).launch {
            try {
                coordinator.handleSmsDeliverIntent(intent)
            } finally {
                pendingResult?.finish()
            }
        }
    }
}

/**
 * Required default-SMS `WAP_PUSH_DELIVER` receiver for MMS (`SPEC.md` Section 4.1).
 *
 * Journals raw OMA MMS `NotificationInd` payloads into SQLCipher (`inbound_pdu_journal`)
 * inside [goAsync] before acknowledging completion, persists to `Telephony.Mms.CONTENT_URI`,
 * purges raw PDU bytes upon commit, and downloads or schedules MMS retries.
 */
class WapPushDeliverReceiver : BroadcastReceiver() {
    var accessGuardOverride: TelephonyAccessGuard? = null
    var inboundPduCoordinatorOverride: InboundPduCoordinator? = null
    var dispatcherOverride: CoroutineDispatcher? = null
    var lastAsyncJob: Job? = null

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION) return

        val entryPoint by lazy {
            runCatching {
                EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    TelephonyWorkersEntryPoint::class.java,
                )
            }.getOrNull()
        }
        val guard = accessGuardOverride ?: entryPoint?.accessGuard() ?: return
        if (!guard.canAcceptInboundCarrierCustody()) return
        val coordinator = inboundPduCoordinatorOverride ?: entryPoint?.inboundPduCoordinator() ?: return

        val pendingResult = goAsync()
        val dispatcher = dispatcherOverride ?: Dispatchers.IO
        lastAsyncJob = CoroutineScope(SupervisorJob() + dispatcher).launch {
            try {
                coordinator.handleWapPushDeliverIntent(intent)
            } finally {
                pendingResult?.finish()
            }
        }
    }
}

/**
 * Required default-SMS `RESPOND_VIA_MESSAGE` service (`SPEC.md` Section 4.1).
 *
 * Queues quick-reply sends durably in `outbound_queue` and dispatches via `SmsManager`.
 */
class HeadlessSmsSendService : Service() {
    var accessGuardOverride: TelephonyAccessGuard? = null
    var outboundSmsCoordinatorOverride: OutboundSmsCoordinator? = null
    var dispatcherOverride: CoroutineDispatcher? = null
    var lastAsyncJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != TelephonyManager.ACTION_RESPOND_VIA_MESSAGE) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val entryPoint by lazy {
            runCatching {
                EntryPointAccessors.fromApplication(
                    applicationContext,
                    TelephonyWorkersEntryPoint::class.java,
                )
            }.getOrNull()
        }
        val guard = accessGuardOverride ?: entryPoint?.accessGuard()
        val coordinator = outboundSmsCoordinatorOverride ?: entryPoint?.outboundSmsCoordinator()
        if (guard == null || !guard.canAcceptInboundCarrierCustody() || coordinator == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val payload = SmsIntentPayloadParser.parse(intent)
        if (payload == null || payload.recipients.isEmpty() || payload.bodyText.isBlank()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val dispatcher = dispatcherOverride ?: Dispatchers.IO
        lastAsyncJob = CoroutineScope(SupervisorJob() + dispatcher).launch {
            try {
                coordinator.enqueueAndSend(
                    recipients = payload.recipients,
                    messageBody = payload.bodyText,
                    subscriptionId = payload.subscriptionId,
                    sourceAction = SOURCE_RESPOND_VIA_MESSAGE,
                )
            } finally {
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    companion object {
        const val SOURCE_RESPOND_VIA_MESSAGE = "RESPOND_VIA_MESSAGE"
    }
}
