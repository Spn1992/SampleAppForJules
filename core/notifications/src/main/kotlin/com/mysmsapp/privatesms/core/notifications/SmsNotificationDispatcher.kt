package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import dagger.Binds
import dagger.Lazy
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Dispatches privacy-hardened system notifications on channels declared in
 * [NotificationChannelsContract] (`SPEC.md` Sections 2 & 4.1).
 *
 * All notifications set `VISIBILITY_PRIVATE` with an explicit redacted `publicVersion` so lock
 * screens never expose sender headers, phone numbers, message bodies, or OTP values.
 */
interface SmsNotificationDispatcher {
    fun ensureChannelsRegistered()

    fun notifyIncomingSms(
        messageUri: Uri?,
        sender: String,
        body: String,
        subId: Int = -1,
        threadId: Long? = null,
    )

    fun notifyIncomingMms(
        mmsUri: Uri?,
        sender: String?,
        subject: String?,
        retryableDownloadPending: Boolean,
        subId: Int = -1,
        threadId: Long? = null,
    )

    fun notifyFailedMessage(
        messageUri: Uri?,
        recipient: String,
    )

    fun notifyBackupUnlockRequired() {}
}

object NotificationChannelRouter {
    const val CHANNEL_PERSONAL = "messages_personal"
    const val CHANNEL_TRANSACTIONS = "messages_transactions"
    const val CHANNEL_OTP = "messages_otp"
    const val CHANNEL_PROMOTIONS = "messages_promotions"
    const val CHANNEL_FAILED = "failed_messages"
    const val CHANNEL_BACKUP_STATUS = "backup_status"
    const val EXTRA_OPEN_BACKUP = "com.mysmsapp.privatesms.extra.OPEN_BACKUP"

    private val otpKeywordRegex = Regex(
        pattern = "\\b(otp|one[-\\s]?time\\s+password|verification\\s+code|login\\s+code|passcode)\\b",
        option = RegexOption.IGNORE_CASE,
    )
    private val otpDigitsRegex = Regex("\\b\\d{4,8}\\b")

    fun isOtpMessage(body: String): Boolean =
        otpKeywordRegex.containsMatchIn(body) && otpDigitsRegex.containsMatchIn(body)

    fun selectIncomingChannelId(sender: String?, body: String?): String {
        val text = body.orEmpty()
        if (isOtpMessage(text)) {
            return CHANNEL_OTP
        }
        val normalizedSender = sender.orEmpty().trim().uppercase(Locale.ROOT)
        return when {
            normalizedSender.endsWith("-P") || normalizedSender.startsWith("140") -> CHANNEL_PROMOTIONS
            normalizedSender.endsWith("-T") ||
                normalizedSender.endsWith("-S") ||
                normalizedSender.endsWith("-G") -> CHANNEL_TRANSACTIONS
            else -> CHANNEL_PERSONAL
        }
    }
}

@Singleton
class AndroidSmsNotificationDispatcher private constructor(
    private val context: Context,
    private val privacyFilterProvider: (() -> MessageNotificationPrivacyFilter?)?,
) : SmsNotificationDispatcher {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        privacyFilter: Lazy<MessageNotificationPrivacyFilter>,
    ) : this(context = context, privacyFilterProvider = { privacyFilter.get() })

    constructor(context: Context) : this(context = context, privacyFilterProvider = null)

    constructor(
        context: Context,
        privacyFilter: MessageNotificationPrivacyFilter,
    ) : this(
        context = context,
        privacyFilterProvider = { privacyFilter },
    )

    override fun ensureChannelsRegistered() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        for (spec in NotificationChannelsContract.allChannels) {
            val importance = if (spec.silentByDefault) {
                NotificationManager.IMPORTANCE_LOW
            } else {
                NotificationManager.IMPORTANCE_HIGH
            }
            val channel = NotificationChannel(
                spec.channelId,
                channelDisplayName(spec.channelId),
                importance,
            ).apply {
                if (spec.silentByDefault) {
                    setSound(null, null)
                    enableVibration(false)
                }
                lockscreenVisibility = if (spec.redactSensitiveLockScreenPreview) {
                    Notification.VISIBILITY_PRIVATE
                } else {
                    Notification.VISIBILITY_PUBLIC
                }
            }
            manager.createNotificationChannel(channel)
        }
    }

    override fun notifyIncomingSms(
        messageUri: Uri?,
        sender: String,
        body: String,
        subId: Int,
        threadId: Long?,
    ) {
        if (!isIncomingNotificationPermitted(threadId, sender, messageUri)) return
        ensureChannelsRegistered()
        if (!canPostNotifications()) return

        val channelId = NotificationChannelRouter.selectIncomingChannelId(sender, body)
        val channelSpec = NotificationChannelsContract.allChannels.firstOrNull { it.channelId == channelId }
        val publicRedacted = buildRedactedPublicNotification(
            channelId = channelId,
            redactedText = "New message",
        )
        val title = sender.ifBlank { "New message" }
        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicRedacted)
            .setAutoCancel(true)
            .setSilent(channelSpec?.silentByDefault == true)
            .apply {
                buildLaunchPendingIntent(requestCode = notificationIdFor(messageUri, "sms"))?.let {
                    setContentIntent(it)
                }
            }
            .build()

        postSafely(notificationIdFor(messageUri, "sms"), notification)
    }

    override fun notifyIncomingMms(
        mmsUri: Uri?,
        sender: String?,
        subject: String?,
        retryableDownloadPending: Boolean,
        subId: Int,
        threadId: Long?,
    ) {
        if (!isIncomingNotificationPermitted(threadId, sender, mmsUri)) return
        ensureChannelsRegistered()
        if (!canPostNotifications()) return

        val channelId = NotificationChannelRouter.selectIncomingChannelId(sender, subject)
        val channelSpec = NotificationChannelsContract.allChannels.firstOrNull { it.channelId == channelId }
        val publicRedacted = buildRedactedPublicNotification(
            channelId = channelId,
            redactedText = "New multimedia message",
        )
        val title = sender?.takeIf { it.isNotBlank() } ?: "New MMS"
        val preview = when {
            retryableDownloadPending -> "MMS ready to download when mobile data is available"
            !subject.isNullOrBlank() -> "MMS · $subject"
            else -> "New multimedia message"
        }
        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(title)
            .setContentText(preview)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicRedacted)
            .setAutoCancel(true)
            .setSilent(channelSpec?.silentByDefault == true)
            .apply {
                buildLaunchPendingIntent(requestCode = notificationIdFor(mmsUri, "mms"))?.let {
                    setContentIntent(it)
                }
            }
            .build()

        postSafely(notificationIdFor(mmsUri, "mms"), notification)
    }

    override fun notifyFailedMessage(
        messageUri: Uri?,
        recipient: String,
    ) {
        ensureChannelsRegistered()
        if (!canPostNotifications()) return

        val channelId = NotificationChannelRouter.CHANNEL_FAILED
        val publicRedacted = buildRedactedPublicNotification(
            channelId = channelId,
            redactedText = "Message not sent",
        )
        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Message not sent")
            .setContentText(
                if (recipient.isNotBlank()) {
                    "Tap to review failed reply to $recipient"
                } else {
                    "Tap to review failed message"
                },
            )
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicRedacted)
            .setAutoCancel(true)
            .apply {
                buildLaunchPendingIntent(requestCode = notificationIdFor(messageUri, "failed"))?.let {
                    setContentIntent(it)
                }
            }
            .build()

        postSafely(notificationIdFor(messageUri, "failed"), notification)
    }

    override fun notifyBackupUnlockRequired() {
        ensureChannelsRegistered()
        if (!canPostNotifications()) return

        val channelId = NotificationChannelRouter.CHANNEL_BACKUP_STATUS
        val publicRedacted = buildRedactedPublicNotification(
            channelId = channelId,
            redactedText = "Backup status",
        )
        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("Scheduled backup ready")
            .setContentText("Tap to unlock your backup passphrase and complete backup")
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicRedacted)
            .setAutoCancel(true)
            .setSilent(true)
            .apply {
                buildBackupLaunchPendingIntent()?.let { setContentIntent(it) }
            }
            .build()

        postSafely(BACKUP_UNLOCK_NOTIFICATION_ID, notification)
    }

    private fun buildBackupLaunchPendingIntent(): PendingIntent? {
        val launchIntent = context.packageManager
            .getLaunchIntentForPackage(context.packageName)
            ?.apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(NotificationChannelRouter.EXTRA_OPEN_BACKUP, true)
            } ?: return null
        return PendingIntent.getActivity(
            context,
            BACKUP_UNLOCK_NOTIFICATION_ID,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun buildRedactedPublicNotification(
        channelId: String,
        redactedText: String,
    ): Notification = NotificationCompat.Builder(context, channelId)
        .setSmallIcon(android.R.drawable.sym_action_chat)
        .setContentTitle(AppBrandConfig.DEFAULT_APP_NAME)
        .setContentText(redactedText)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .build()

    private fun buildLaunchPendingIntent(requestCode: Int): PendingIntent? {
        val launchIntent = context.packageManager
            .getLaunchIntentForPackage(context.packageName)
            ?.apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            } ?: return null
        return PendingIntent.getActivity(
            context,
            requestCode,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun isIncomingNotificationPermitted(
        threadId: Long?,
        sender: String?,
        messageUri: Uri?,
    ): Boolean {
        val filter = privacyFilterProvider?.let { runCatching { it.invoke() }.getOrNull() } ?: return true
        return runCatching {
            runBlocking(Dispatchers.IO) {
                filter.shouldPostIncomingNotification(
                    threadId = threadId,
                    senderAddress = sender,
                    providerMessageUri = messageUri?.toString(),
                )
            }
        }.getOrDefault(true)
    }

    private fun canPostNotifications(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun postSafely(id: Int, notification: Notification) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        try {
            manager.notify(id, notification)
        } catch (_: SecurityException) {
            // Permission revoked concurrently; message is already safely persisted in TelephonyProvider.
        }
    }

    private fun notificationIdFor(uri: Uri?, prefix: String): Int {
        val key = "$prefix:${uri?.toString() ?: System.nanoTime()}"
        return key.hashCode() and 0x7FFFFFFF
    }

    private fun channelDisplayName(channelId: String): String = when (channelId) {
        "messages_personal" -> "Personal Messages"
        "messages_transactions" -> "Transactions & Service Alerts"
        "messages_otp" -> "One-Time Passwords (OTP)"
        "messages_promotions" -> "Promotions"
        "reminders" -> "Smart Reminders"
        "bills" -> "Bill Reminders"
        "scheduled_messages" -> "Scheduled Messages"
        "failed_messages" -> "Failed Messages"
        "backup_status" -> "Backup Status"
        else -> channelId
    }

    companion object {
        const val BACKUP_UNLOCK_NOTIFICATION_ID = 4201
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class NotificationsModule {
    @Binds
    @Singleton
    abstract fun bindSmsNotificationDispatcher(
        impl: AndroidSmsNotificationDispatcher,
    ): SmsNotificationDispatcher
}
