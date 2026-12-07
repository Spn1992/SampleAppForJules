package com.mysmsapp.privatesms.core.telephony.manifest

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.provider.Telephony
import android.telephony.SubscriptionManager
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import dagger.hilt.internal.GeneratedComponentManagerHolder
import javax.inject.Inject

@EntryPoint
@InstallIn(SingletonComponent::class)
interface TelephonyReceiverEntryPoint {
    fun accessGuard(): TelephonyAccessGuard
    fun mmsTransportCoordinator(): MmsTransportCoordinator
}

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
    }
}

/**
 * Required default-SMS `WAP_PUSH_DELIVER` receiver for MMS (`SPEC.md` Section 4.1).
 * Guarded by `android.permission.BROADCAST_WAP_PUSH` in `AndroidManifest.xml`.
 */
class WapPushDeliverReceiver : BroadcastReceiver() {
    var accessGuard: TelephonyAccessGuard? = null
    var mmsTransportCoordinator: MmsTransportCoordinator? = null

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION) return
        val mimeType = intent.type
        if (mimeType != null && !mimeType.equals(MMS_WAP_PUSH_MIME_TYPE, ignoreCase = true)) {
            return
        }
        ensureDependencies(context)
        val guard = accessGuard ?: return
        if (!guard.canAccessTelephonyProvider()) {
            return
        }
        val coordinator = mmsTransportCoordinator ?: return
        val rawPdu = intent.getByteArrayExtra(EXTRA_WAP_PUSH_DATA) ?: return
        val subscriptionId = extractSubscriptionId(intent)
        coordinator.handleInboundWapPush(
            rawPduBytes = rawPdu,
            subscriptionId = subscriptionId,
        )
    }

    private fun ensureDependencies(context: Context) {
        if (accessGuard != null && mmsTransportCoordinator != null) return
        val app = context.applicationContext
        if (app is GeneratedComponentManagerHolder) {
            val entryPoint = EntryPointAccessors.fromApplication(app, TelephonyReceiverEntryPoint::class.java)
            if (accessGuard == null) accessGuard = entryPoint.accessGuard()
            if (mmsTransportCoordinator == null) mmsTransportCoordinator = entryPoint.mmsTransportCoordinator()
        }
    }

    private fun extractSubscriptionId(intent: Intent): Int {
        val candidates = listOf(
            SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX,
            "subscription",
            "sub_id",
        )
        for (key in candidates) {
            if (intent.hasExtra(key)) {
                val subId = intent.getIntExtra(key, SubscriptionManager.DEFAULT_SUBSCRIPTION_ID)
                if (subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                    return subId
                }
            }
        }
        return SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
    }

    companion object {
        const val MMS_WAP_PUSH_MIME_TYPE: String = "application/vnd.wap.mms-message"
        const val EXTRA_WAP_PUSH_DATA: String = "data"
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
