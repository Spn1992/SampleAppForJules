package com.mysmsapp.privatesms.telephony

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.provider.Telephony

/**
 * Default SMS `SMS_DELIVER` receiver (`SPEC.md` Section 4.1).
 * Validates incoming intent action and stops processing immediately if no longer default SMS app.
 */
class SmsDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return
        if (Telephony.Sms.getDefaultSmsPackage(context) != context.packageName) return
    }
}

/**
 * Default SMS `WAP_PUSH_DELIVER` MMS receiver (`SPEC.md` Section 4.1).
 */
class MmsWapPushDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION) return
        if (Telephony.Sms.getDefaultSmsPackage(context) != context.packageName) return
    }
}

/**
 * Default SMS `ACTION_RESPOND_VIA_MESSAGE` headless quick-reply service (`SPEC.md` Section 4.1).
 */
class HeadlessSmsSendService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
