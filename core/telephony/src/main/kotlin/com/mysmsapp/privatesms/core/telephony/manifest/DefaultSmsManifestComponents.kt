package com.mysmsapp.privatesms.core.telephony.manifest

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.provider.Telephony
import com.mysmsapp.privatesms.core.telephony.MmsEngineLocator
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Required default-SMS `SMS_DELIVER` receiver (`SPEC.md` Section 4.1).
 * Guarded by `android.permission.BROADCAST_SMS` in `AndroidManifest.xml` and gated at runtime
 * by [TelephonyAccessGuard] so incomplete onboarding never touches Telephony provider state.
 */
@AndroidEntryPoint
class SmsDeliverReceiver : BroadcastReceiver() {
    @Inject
    lateinit var accessGuard: TelephonyAccessGuard

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return
        if (!::accessGuard.isInitialized || !accessGuard.canAccessTelephonyProvider()) {
            return
        }
        MmsEngineLocator.get(context).logger.i("SmsDeliverReceiver", "sms_deliver_received")
    }
}

/**
 * Required default-SMS `WAP_PUSH_DELIVER` receiver for MMS (`SPEC.md` Section 4.1).
 * Guarded by `android.permission.BROADCAST_WAP_PUSH` in `AndroidManifest.xml`, gated by
 * [TelephonyAccessGuard], and delegated to [MmsEngineLocator] for bounded AOSP PDU parsing
 * and SIM-bound `SmsManager.downloadMultimediaMessage` IPC.
 */
@AndroidEntryPoint
class WapPushDeliverReceiver : BroadcastReceiver() {
    @Inject
    lateinit var accessGuard: TelephonyAccessGuard

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION) return
        if (!::accessGuard.isInitialized || !accessGuard.canAccessTelephonyProvider()) {
            return
        }
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                MmsEngineLocator.get(appContext).wapPushProcessor.processWapPushIntent(intent)
            } finally {
                pendingResult?.finish()
            }
        }
    }
}

/**
 * Required default-SMS `RESPOND_VIA_MESSAGE` service (`SPEC.md` Section 4.1).
 * Guarded by `android.permission.SEND_RESPOND_VIA_MESSAGE` in `AndroidManifest.xml`.
 */
@AndroidEntryPoint
class HeadlessSmsSendService : Service() {
    @Inject
    lateinit var accessGuard: TelephonyAccessGuard

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
