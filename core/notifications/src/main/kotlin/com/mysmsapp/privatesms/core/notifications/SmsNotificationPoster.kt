package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.mysmsapp.privatesms.core.model.MessageCategory
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

data class PostedNotificationRecord(
    val notificationId: Int,
    val channelId: String,
    val title: String,
    val body: String,
    val redactLockScreen: Boolean,
)

interface SmsNotificationPoster {
    fun ensureChannelsRegistered()

    fun postIncomingMessageNotification(
        notificationId: Int,
        senderTitle: String,
        previewText: String,
        category: MessageCategory,
        isOtp: Boolean = false,
    ): Boolean

    fun postFailureNotification(
        notificationId: Int,
        title: String,
        detail: String,
    ): Boolean

    companion object {
        const val CHANNEL_PERSONAL = "messages_personal"
        const val CHANNEL_TRANSACTIONS = "messages_transactions"
        const val CHANNEL_OTP = "messages_otp"
        const val CHANNEL_PROMOTIONS = "messages_promotions"
        const val CHANNEL_FAILED = "failed_messages"

        fun resolveIncomingChannelId(
            category: MessageCategory,
            isOtp: Boolean,
        ): String = when {
            isOtp -> CHANNEL_OTP
            category == MessageCategory.TRANSACTIONS -> CHANNEL_TRANSACTIONS
            category == MessageCategory.PROMOTIONS -> CHANNEL_PROMOTIONS
            else -> CHANNEL_PERSONAL
        }
    }
}

@Singleton
class AndroidSmsNotificationPoster @Inject constructor(
    @ApplicationContext private val context: Context,
) : SmsNotificationPoster {

    private val channelSpecsById: Map<String, NotificationChannelSpec> =
        NotificationChannelsContract.allChannels.associateBy { it.channelId }

    override fun ensureChannelsRegistered() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channels = NotificationChannelsContract.allChannels.map { spec ->
            val importance = if (spec.silentByDefault) {
                NotificationManager.IMPORTANCE_LOW
            } else {
                NotificationManager.IMPORTANCE_HIGH
            }
            NotificationChannel(
                spec.channelId,
                channelDisplayName(spec.channelId),
                importance,
            ).apply {
                lockscreenVisibility = if (spec.redactSensitiveLockScreenPreview) {
                    Notification.VISIBILITY_PRIVATE
                } else {
                    Notification.VISIBILITY_PUBLIC
                }
                if (spec.silentByDefault) {
                    setSound(null, null)
                    enableVibration(false)
                }
            }
        }
        manager.createNotificationChannels(channels)
    }

    override fun postIncomingMessageNotification(
        notificationId: Int,
        senderTitle: String,
        previewText: String,
        category: MessageCategory,
        isOtp: Boolean,
    ): Boolean {
        val channelId = SmsNotificationPoster.resolveIncomingChannelId(category, isOtp)
        val spec = channelSpecsById[channelId]
        return postNotification(
            notificationId = notificationId,
            channelId = channelId,
            title = senderTitle,
            body = previewText,
            silent = spec?.silentByDefault == true,
            redactLockScreen = spec?.redactSensitiveLockScreenPreview != false,
            publicFallbackTitle = "MySMSApp",
            publicFallbackBody = "New message received",
        )
    }

    override fun postFailureNotification(
        notificationId: Int,
        title: String,
        detail: String,
    ): Boolean {
        val spec = channelSpecsById[SmsNotificationPoster.CHANNEL_FAILED]
        return postNotification(
            notificationId = notificationId,
            channelId = SmsNotificationPoster.CHANNEL_FAILED,
            title = title,
            body = detail,
            silent = spec?.silentByDefault == true,
            redactLockScreen = spec?.redactSensitiveLockScreenPreview != false,
            publicFallbackTitle = "MySMSApp",
            publicFallbackBody = "Message delivery requires attention",
        )
    }

    private fun postNotification(
        notificationId: Int,
        channelId: String,
        title: String,
        body: String,
        silent: Boolean,
        redactLockScreen: Boolean,
        publicFallbackTitle: String,
        publicFallbackBody: String,
    ): Boolean {
        if (!hasPostNotificationPermission()) {
            return false
        }
        ensureChannelsRegistered()
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setSilent(silent)
            .setPriority(
                if (silent) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_HIGH,
            )

        if (redactLockScreen) {
            val publicVersion = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.sym_action_chat)
                .setContentTitle(publicFallbackTitle)
                .setContentText(publicFallbackBody)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .build()
            builder.setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion)
        } else {
            builder.setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        }

        manager.notify(notificationId, builder.build())
        return true
    }

    private fun hasPostNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun channelDisplayName(channelId: String): String = when (channelId) {
        "messages_personal" -> "Personal Messages"
        "messages_transactions" -> "Transactions & Service Alerts"
        "messages_otp" -> "One-Time Passwords (OTP)"
        "messages_promotions" -> "Promotions & Offers"
        "reminders" -> "Smart Reminders"
        "bills" -> "Bill Due Alerts"
        "scheduled_messages" -> "Scheduled Messages"
        "failed_messages" -> "Failed Messages & MMS Retries"
        "backup_status" -> "Encrypted Backup Status"
        else -> channelId
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class NotificationsModule {
    @Binds
    @Singleton
    abstract fun bindSmsNotificationPoster(
        impl: AndroidSmsNotificationPoster,
    ): SmsNotificationPoster
}
