package com.mysmsapp.privatesms.feature.settings

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory

/**
 * Trigger invoked from Settings to enqueue an immediate one-time retention cleanup job.
 * Bound in `:app` to [com.mysmsapp.privatesms.RetentionCleanupWorker.enqueueOneTimeCleanup].
 */
fun interface RetentionCleanupTrigger {
    fun enqueueImmediateCleanup()
}

/**
 * Live Android notification channel status shown in the Settings Notifications card.
 */
data class NotificationChannelStatus(
    val channelId: String,
    val title: String,
    val statusLabel: String,
    val isMuted: Boolean = false,
)

/**
 * Lightweight UI summary of a persisted scoped move rule for the Smart Sorting & Rules card.
 */
data class SavedMoveRuleSummary(
    val ruleId: String,
    val sender: String,
    val scope: RuleScope,
    val destinationCategory: SmsCategory,
    val customFolderName: String?,
) {
    val destinationLabel: String
        get() = customFolderName?.takeIf { it.isNotBlank() } ?: destinationCategory.name.lowercase().replaceFirstChar { it.uppercase() }
}

/**
 * Matching mode for user-defined cross-sender keyword sorting rules.
 */
enum class KeywordRuleMatchStrategy {
    CONTAINS,
    WHOLE_WORD,
}

/**
 * Lightweight UI summary of a persisted cross-sender keyword sorting rule.
 */
data class SavedKeywordRuleSummary(
    val ruleId: String,
    val keyword: String,
    val matchStrategy: KeywordRuleMatchStrategy = KeywordRuleMatchStrategy.CONTAINS,
    val destinationCategory: SmsCategory = SmsCategory.PERSONAL,
    val customFolderName: String? = null,
    val isEnabled: Boolean = true,
) {
    val destinationLabel: String
        get() = customFolderName?.takeIf { it.isNotBlank() } ?: destinationCategory.name.lowercase().replaceFirstChar { it.uppercase() }
}

/**
 * Lightweight UI summary of a user-created custom folder for the Smart Sorting & Rules card.
 */
data class CustomFolderSummary(
    val folderId: String,
    val displayName: String,
)

/**
 * Reads live notification channel importance from Android's [NotificationManager] without
 * throwing on Robolectric or headless test environments.
 */
object NotificationChannelStatusReader {
    const val CHANNEL_PERSONAL = "messages_personal"
    const val CHANNEL_TRANSACTIONS = "messages_transactions"
    const val CHANNEL_OTP = "messages_otp"
    const val CHANNEL_PROMOTIONS = "messages_promotions"

    private val categoryChannels =
        listOf(
            CHANNEL_PERSONAL to "Personal Messages",
            CHANNEL_TRANSACTIONS to "Transactions & Service Alerts",
            CHANNEL_OTP to "One-Time Passwords (OTP)",
            CHANNEL_PROMOTIONS to "Promotions",
        )

    fun defaultChannels(): List<NotificationChannelStatus> =
        categoryChannels.map { (id, title) ->
            val defaultStatus =
                if (id == CHANNEL_PROMOTIONS) {
                    "Silent"
                } else {
                    "Alerting"
                }
            NotificationChannelStatus(
                channelId = id,
                title = title,
                statusLabel = defaultStatus,
                isMuted = false,
            )
        }

    fun readChannels(context: Context): List<NotificationChannelStatus> {
        val manager =
            runCatching { context.getSystemService(NotificationManager::class.java) }.getOrNull()
                ?: return defaultChannels()

        return categoryChannels.map { (id, title) ->
            val channel = runCatching { manager.getNotificationChannel(id) }.getOrNull()
            if (channel == null) {
                val defaultStatus = if (id == CHANNEL_PROMOTIONS) "Silent" else "Alerting"
                NotificationChannelStatus(
                    channelId = id,
                    title = title,
                    statusLabel = defaultStatus,
                    isMuted = false,
                )
            } else {
                when (channel.importance) {
                    NotificationManager.IMPORTANCE_NONE ->
                        NotificationChannelStatus(
                            channelId = id,
                            title = title,
                            statusLabel = "Muted",
                            isMuted = true,
                        )

                    NotificationManager.IMPORTANCE_MIN,
                    NotificationManager.IMPORTANCE_LOW,
                    ->
                        NotificationChannelStatus(
                            channelId = id,
                            title = title,
                            statusLabel = "Silent",
                            isMuted = false,
                        )

                    else ->
                        NotificationChannelStatus(
                            channelId = id,
                            title = title,
                            statusLabel = "Alerting",
                            isMuted = false,
                        )
                }
            }
        }
    }
}

/**
 * Builds Android system intents for app-wide and per-channel notification settings.
 */
object SettingsNotificationIntentFactory {
    fun buildAppNotificationSettingsIntent(packageName: String): Intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun buildChannelNotificationSettingsIntent(
        packageName: String,
        channelId: String,
    ): Intent =
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
}
