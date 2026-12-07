package com.mysmsapp.privatesms.core.telephony.manifest

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.provider.Settings
import android.provider.Telephony
import android.telephony.SmsMessage

/**
 * Required default-SMS `SMS_DELIVER` receiver (`SPEC.md` Section 4.1).
 *
 * Disabled in `AndroidManifest.xml` while `SmsPersistenceCapability.IS_ENABLED` is `false`.
 * If Android delivers an `SMS_DELIVER` broadcast to an upgraded install before role handoff
 * completes, this receiver unconditionally performs an emergency fallback insert into
 * [Telephony.Sms.Inbox.CONTENT_URI] (`content://sms/inbox`) without checking
 * `isOnboardingCompletedSync()`, preventing silent carrier message loss.
 */
class SmsDeliverReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return

        val messages = runCatching {
            Telephony.Sms.Intents.getMessagesFromIntent(intent)
        }.getOrNull().orEmpty().filterNotNull()

        if (messages.isEmpty()) return

        val validParts = messages.filter { part ->
            runCatching {
                part.displayOriginatingAddress != null ||
                    part.originatingAddress != null ||
                    part.displayMessageBody != null ||
                    part.messageBody != null
            }.getOrDefault(false)
        }
        if (validParts.isEmpty()) return

        val first = validParts.first()
        val address = validParts.firstNotNullOfOrNull { part ->
            runCatching { part.displayOriginatingAddress ?: part.originatingAddress }.getOrNull()
        }.orEmpty()
        val body = buildString {
            validParts.forEach { part ->
                append(runCatching { part.displayMessageBody ?: part.messageBody }.getOrNull().orEmpty())
            }
        }
        val receivedAtMs = System.currentTimeMillis()
        val sentAtMs = runCatching { first.timestampMillis }.getOrDefault(0L)
            .takeIf { it > 0L } ?: receivedAtMs

        val values = ContentValues().apply {
            put(Telephony.Sms.ADDRESS, address)
            put(Telephony.Sms.BODY, body)
            put(Telephony.Sms.DATE, receivedAtMs)
            put(Telephony.Sms.DATE_SENT, sentAtMs)
            put(Telephony.Sms.READ, 0)
            put(Telephony.Sms.SEEN, 0)
            put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
            put(Telephony.Sms.PROTOCOL, runCatching { first.protocolIdentifier }.getOrDefault(0))
            put(
                Telephony.Sms.REPLY_PATH_PRESENT,
                if (runCatching { first.isReplyPathPresent }.getOrDefault(false)) 1 else 0,
            )
            runCatching { first.serviceCenterAddress }.getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?.let { put(Telephony.Sms.SERVICE_CENTER, it) }
            runCatching { first.pseudoSubject }.getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?.let { put(Telephony.Sms.SUBJECT, it) }
            extractSubscriptionId(intent)?.let { subId ->
                put(Telephony.Sms.SUBSCRIPTION_ID, subId)
            }
        }

        try {
            context.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, values)
        } catch (_: SecurityException) {
            // Best-effort emergency fallback; never log SMS content or sender PII.
        } catch (_: IllegalArgumentException) {
            // Provider unavailable on stripped headless environments.
        }
    }

    private fun extractSubscriptionId(intent: Intent): Int? {
        val indexKey = "android.telephony.extra.SUBSCRIPTION_INDEX"
        if (intent.hasExtra(indexKey)) {
            val subId = intent.getIntExtra(indexKey, -1)
            if (subId >= 0) return subId
        }
        if (intent.hasExtra("subscription")) {
            val subId = intent.getIntExtra("subscription", -1)
            if (subId >= 0) return subId
        }
        return null
    }
}

/**
 * Required default-SMS `WAP_PUSH_DELIVER` receiver for MMS (`SPEC.md` Section 4.1).
 * Disabled in `AndroidManifest.xml` while `SmsPersistenceCapability.IS_ENABLED` is `false`.
 */
class WapPushDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION) return
    }
}

/**
 * Required default-SMS `RESPOND_VIA_MESSAGE` service (`SPEC.md` Section 4.1).
 *
 * Disabled in `AndroidManifest.xml` while `SmsPersistenceCapability.IS_ENABLED` is `false`.
 * If invoked on a legacy install before role handoff completes, posts a visible failure
 * notification guiding the user to restore their stock default SMS app so call quick-replies
 * are never dropped silently.
 */
class HeadlessSmsSendService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null) {
            postRespondViaMessageFailureNotification()
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }

    private fun postRespondViaMessageFailureNotification() {
        val notificationManager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_FAILED_MESSAGES,
            "Failed Messages",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Alerts when an SMS quick-reply cannot be sent during Safe Preview handoff"
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        notificationManager.createNotificationChannel(channel)

        val handoffIntent = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            NOTIFICATION_ID_FAILED_QUICK_REPLY,
            handoffIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val messageText =
            "MySMSApp is in Safe Preview mode and did not send your quick-reply SMS. Tap to switch back to your default SMS app."
        val notification = Notification.Builder(this, CHANNEL_FAILED_MESSAGES)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Quick-reply SMS not sent")
            .setContentText(messageText)
            .setStyle(Notification.BigTextStyle().bigText(messageText))
            .setCategory(Notification.CATEGORY_ERROR)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        try {
            notificationManager.notify(NOTIFICATION_ID_FAILED_QUICK_REPLY, notification)
        } catch (_: SecurityException) {
            // Ignore if system blocks notification delivery without POST_NOTIFICATIONS.
        }
    }

    companion object {
        const val CHANNEL_FAILED_MESSAGES = "failed_messages"
        const val NOTIFICATION_ID_FAILED_QUICK_REPLY = 4101
    }
}
