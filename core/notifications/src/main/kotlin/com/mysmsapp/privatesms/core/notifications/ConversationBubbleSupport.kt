package com.mysmsapp.privatesms.core.notifications

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/**
 * Manages PII-free long-lived conversation shortcuts and Android Bubbles metadata for
 * incoming personal messaging notifications.
 */
object ConversationBubbleSupport {
    const val SHORTCUT_PREFIX: String = "conv_"
    internal const val DEFAULT_BUBBLE_DESIRED_HEIGHT_DP: Int = 600
    private const val SHORTCUT_HASH_HEX_LENGTH: Int = 16
    private const val ACTION_SALT_BUBBLE: Int = 7
    private const val CONVERSATION_SHORTCUT_CATEGORY: String = "android.shortcut.conversation"

    fun shortcutIdForConversation(
        threadId: Long?,
        sender: String?,
    ): String? {
        val canonicalKey =
            PerThreadNotificationChannelManager.canonicalThreadKey(
                threadId = threadId,
                sender = sender,
            ) ?: return null
        val digest =
            MessageDigest
                .getInstance("SHA-256")
                .digest(canonicalKey.trim().lowercase(Locale.ROOT).toByteArray(StandardCharsets.UTF_8))
        val hex =
            buildString(SHORTCUT_HASH_HEX_LENGTH) {
                for (i in 0 until SHORTCUT_HASH_HEX_LENGTH / 2) {
                    append(String.format(Locale.ROOT, "%02x", digest[i].toInt() and 0xFF))
                }
            }
        return "$SHORTCUT_PREFIX$hex"
    }

    @Suppress("LongParameterList")
    internal fun publishConversationShortcut(
        context: Context,
        shortcutId: String,
        sender: String,
        displayTitle: String,
        senderPerson: Person,
        threadId: Long?,
    ): Boolean {
        val label = displayTitle.trim().ifBlank { sender.trim() }
        if (label.isEmpty()) return false
        val shortcutIntent = buildConversationShortcutIntent(context, sender, threadId)
        val icon = IconCompat.createWithResource(context, android.R.drawable.sym_action_chat)
        val shortcut =
            ShortcutInfoCompat
                .Builder(context, shortcutId)
                .setShortLabel(label)
                .setLongLived(true)
                .setPerson(senderPerson)
                .setCategories(setOf(CONVERSATION_SHORTCUT_CATEGORY))
                .setIcon(icon)
                .setIntent(shortcutIntent)
                .build()
        return runCatching {
            ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)
        }.getOrDefault(false)
    }

    internal fun buildBubbleMetadata(
        context: Context,
        notificationId: Int,
        sender: String,
        threadId: Long?,
    ): NotificationCompat.BubbleMetadata {
        val bubbleIntent =
            Intent(Intent.ACTION_VIEW).apply {
                component =
                    ComponentName(
                        context.packageName,
                        NotificationActionContract.BUBBLE_ACTIVITY_CLASS_NAME,
                    )
                putExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, true)
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER, sender)
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, threadId ?: -1L)
            }
        val mutabilityFlag =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE
            } else {
                0
            }
        val bubblePendingIntent =
            PendingIntent.getActivity(
                context,
                NotificationChannelSupport.requestCodeForAction(notificationId, ACTION_SALT_BUBBLE),
                bubbleIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or mutabilityFlag,
            )
        val icon = IconCompat.createWithResource(context, android.R.drawable.sym_action_chat)
        return NotificationCompat.BubbleMetadata
            .Builder(bubblePendingIntent, icon)
            .setDesiredHeight(DEFAULT_BUBBLE_DESIRED_HEIGHT_DP)
            .setAutoExpandBubble(false)
            .setSuppressNotification(false)
            .build()
    }

    internal fun clearConversationShortcuts(context: Context) {
        runCatching {
            val existingIds =
                ShortcutManagerCompat
                    .getShortcuts(
                        context,
                        ShortcutManagerCompat.FLAG_MATCH_DYNAMIC or ShortcutManagerCompat.FLAG_MATCH_CACHED,
                    ).map { it.id }
                    .filter { it.startsWith(SHORTCUT_PREFIX) }
            if (existingIds.isNotEmpty()) {
                ShortcutManagerCompat.removeLongLivedShortcuts(context, existingIds)
            }
            ShortcutManagerCompat.removeAllDynamicShortcuts(context)
        }
    }

    private fun buildConversationShortcutIntent(
        context: Context,
        sender: String,
        threadId: Long?,
    ): Intent {
        val baseIntent =
            context.packageManager
                .getLaunchIntentForPackage(context.packageName)
                ?: Intent(Intent.ACTION_VIEW).setComponent(
                    ComponentName(
                        context.packageName,
                        "${context.packageName}.MainActivity",
                    ),
                )
        return Intent(baseIntent).apply {
            action = Intent.ACTION_VIEW
            putExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, true)
            putExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER, sender)
            putExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, threadId ?: -1L)
        }
    }
}
