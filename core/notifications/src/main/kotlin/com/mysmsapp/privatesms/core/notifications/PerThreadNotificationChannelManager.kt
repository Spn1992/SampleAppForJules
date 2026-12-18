package com.mysmsapp.privatesms.core.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.net.Uri
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceDao
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages PII-free dynamic Android [NotificationChannel]s for conversations with custom
 * per-chat notification preferences (`HIGH_PRIORITY`, `SILENT`, custom sound, vibration, or DND
 * bypass).
 *
 * Channel IDs use a deterministic truncated SHA-256 digest (`thread_custom_<16 hex>`) and generic
 * localized display names so system notification settings never leak contact names or phone
 * numbers, even while Whole-App Lock is active.
 */
@Singleton
class PerThreadNotificationChannelManager
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        fun ensureChannelForPreference(preference: ConversationNotificationPreferenceEntity): String =
            ensurePerThreadChannel(context = context, preference = preference)

        fun deleteChannelForThreadKey(threadKey: String) {
            deletePerThreadChannel(context = context, threadKey = threadKey)
        }

        fun deleteChannelById(channelId: String) {
            Companion.deleteChannelById(context = context, channelId = channelId)
        }

        fun deleteAllPerThreadChannels(): Int = Companion.deleteAllPerThreadChannels(context = context)

        companion object {
            const val CHANNEL_PREFIX: String = "thread_custom_"
            private const val HASH_HEX_LENGTH: Int = 16

            fun isPerThreadChannelId(channelId: String?): Boolean = !channelId.isNullOrBlank() && channelId.startsWith(CHANNEL_PREFIX)

            fun channelIdForThreadKey(threadKey: String): String {
                val normalized = threadKey.trim().lowercase(Locale.ROOT)
                val digest =
                    MessageDigest
                        .getInstance("SHA-256")
                        .digest(normalized.toByteArray(StandardCharsets.UTF_8))
                val hex =
                    buildString(HASH_HEX_LENGTH) {
                        for (i in 0 until HASH_HEX_LENGTH / 2) {
                            append(String.format(Locale.ROOT, "%02x", digest[i].toInt() and 0xFF))
                        }
                    }
                return "$CHANNEL_PREFIX$hex"
            }

            /**
             * Returns candidate preference keys in lookup priority order:
             * `thread:<id>` takes precedence over `sender:<lower>` and `sender:<normalized>`.
             */
            fun candidateThreadKeys(
                threadId: Long?,
                sender: String?,
            ): List<String> {
                val keys = LinkedHashSet<String>(3)
                if (threadId != null && threadId > 0L) {
                    keys.add("thread:$threadId")
                }
                val trimmedSender = sender.orEmpty().trim()
                if (trimmedSender.isNotEmpty()) {
                    val lower = trimmedSender.lowercase(Locale.ROOT)
                    keys.add("sender:$lower")
                    val normalized = SenderAddressNormalizer.DEFAULT.normalize(trimmedSender)
                    if (normalized.isNotEmpty()) {
                        keys.add("sender:$normalized")
                    }
                }
                return keys.toList()
            }

            /**
             * Resolves the highest-priority [ConversationNotificationPreferenceEntity] for a
             * conversation in a single batched database query.
             */
            suspend fun resolvePreferenceForConversation(
                dao: ConversationNotificationPreferenceDao,
                threadId: Long?,
                sender: String?,
            ): ConversationNotificationPreferenceEntity? {
                val keys = candidateThreadKeys(threadId = threadId, sender = sender)
                if (keys.isEmpty()) return null
                val matchesByKey = dao.getByThreadKeys(keys).associateBy { it.threadKey }
                return keys.firstNotNullOfOrNull { key -> matchesByKey[key] }
            }

            fun ensurePerThreadChannel(
                context: Context,
                preference: ConversationNotificationPreferenceEntity,
            ): String {
                val channelId =
                    preference.customChannelId
                        ?.takeIf { isPerThreadChannelId(it) }
                        ?: channelIdForThreadKey(preference.threadKey)
                val manager = context.getSystemService(NotificationManager::class.java) ?: return channelId

                val alertLevel = preference.resolvedAlertLevel()
                val importance =
                    when (alertLevel) {
                        ConversationAlertLevel.MUTED -> NotificationManager.IMPORTANCE_NONE
                        ConversationAlertLevel.SILENT -> NotificationManager.IMPORTANCE_LOW
                        ConversationAlertLevel.HIGH_PRIORITY,
                        ConversationAlertLevel.DEFAULT,
                        -> NotificationManager.IMPORTANCE_HIGH
                    }
                val channelNameRes =
                    when (alertLevel) {
                        ConversationAlertLevel.HIGH_PRIORITY -> R.string.notification_channel_thread_high_priority_name
                        ConversationAlertLevel.SILENT -> R.string.notification_channel_thread_silent_name
                        else -> R.string.notification_channel_thread_custom_name
                    }
                val channel =
                    NotificationChannel(
                        channelId,
                        context.getString(channelNameRes),
                        importance,
                    ).apply {
                        description = context.getString(R.string.notification_channel_thread_custom_description)
                        lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                        applyChannelAlertBehavior(this, alertLevel, preference)
                    }
                manager.createNotificationChannel(channel)
                return channelId
            }

            private fun applyChannelAlertBehavior(
                channel: NotificationChannel,
                alertLevel: ConversationAlertLevel,
                preference: ConversationNotificationPreferenceEntity,
            ) {
                if (alertLevel == ConversationAlertLevel.SILENT || alertLevel == ConversationAlertLevel.MUTED) {
                    channel.setSound(null, null)
                    channel.enableVibration(false)
                    return
                }
                preference.soundUri?.trim()?.takeIf { it.isNotEmpty() }?.let { uriString ->
                    val audioAttributes =
                        AudioAttributes
                            .Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    channel.setSound(Uri.parse(uriString), audioAttributes)
                }
                preference.vibrationEnabled?.let(channel::enableVibration)
                if (preference.bypassDnd) {
                    channel.setBypassDnd(true)
                }
            }

            fun deletePerThreadChannel(
                context: Context,
                threadKey: String,
            ) {
                deleteChannelById(context = context, channelId = channelIdForThreadKey(threadKey))
            }

            fun deleteChannelById(
                context: Context,
                channelId: String,
            ) {
                if (!isPerThreadChannelId(channelId)) return
                val manager = context.getSystemService(NotificationManager::class.java) ?: return
                runCatching { manager.deleteNotificationChannel(channelId) }
            }

            fun deleteAllPerThreadChannels(context: Context): Int {
                val manager = context.getSystemService(NotificationManager::class.java) ?: return 0
                val channelsToDelete =
                    runCatching {
                        manager.notificationChannels
                            .orEmpty()
                            .map { it.id }
                            .filter { isPerThreadChannelId(it) }
                    }.getOrDefault(emptyList())
                var deleted = 0
                for (channelId in channelsToDelete) {
                    if (runCatching { manager.deleteNotificationChannel(channelId) }.isSuccess) {
                        deleted += 1
                    }
                }
                return deleted
            }
        }
    }
