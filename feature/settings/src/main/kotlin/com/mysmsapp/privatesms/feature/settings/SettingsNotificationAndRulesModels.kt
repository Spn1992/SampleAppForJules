package com.mysmsapp.privatesms.feature.settings

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.NotificationChannelRouter
import com.mysmsapp.privatesms.core.notifications.NotificationChannelSupport
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot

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
    val iconKey: String? = null,
    val accentColorKey: String? = null,
    val sortOrder: Int = 0,
)

/**
 * Editing mode for the ViewModel-owned custom folder editor dialog.
 */
enum class CustomFolderEditorMode {
    CREATE,
    EDIT,
}

/**
 * ViewModel-owned UI state for the create/edit custom folder dialog lifecycle.
 */
data class CustomFolderEditorState(
    val mode: CustomFolderEditorMode,
    val targetFolder: CustomFolderSummary? = null,
    val isSaving: Boolean = false,
    val errorMessage: String? = null,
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

    private val categoryChannelRes =
        listOf(
            CHANNEL_PERSONAL to R.string.settings_notification_channel_personal,
            CHANNEL_TRANSACTIONS to R.string.settings_notification_channel_transactions,
            CHANNEL_OTP to R.string.settings_notification_channel_otp,
            CHANNEL_PROMOTIONS to R.string.settings_notification_channel_promotions,
        )

    fun defaultChannels(): List<NotificationChannelStatus> =
        listOf(
            NotificationChannelStatus(
                channelId = CHANNEL_PERSONAL,
                title = "Personal Messages",
                statusLabel = "Alerting",
                isMuted = false,
            ),
            NotificationChannelStatus(
                channelId = CHANNEL_TRANSACTIONS,
                title = "Transactions & Service Alerts",
                statusLabel = "Alerting",
                isMuted = false,
            ),
            NotificationChannelStatus(
                channelId = CHANNEL_OTP,
                title = "One-Time Passwords (OTP)",
                statusLabel = "Alerting",
                isMuted = false,
            ),
            NotificationChannelStatus(
                channelId = CHANNEL_PROMOTIONS,
                title = "Promotions",
                statusLabel = "Silent",
                isMuted = false,
            ),
        )

    fun defaultChannels(context: Context): List<NotificationChannelStatus> =
        categoryChannelRes.map { (id, titleRes) ->
            val defaultStatusRes =
                if (id == CHANNEL_PROMOTIONS) {
                    R.string.settings_notification_status_silent
                } else {
                    R.string.settings_notification_status_alerting
                }
            NotificationChannelStatus(
                channelId = id,
                title = context.getString(titleRes),
                statusLabel = context.getString(defaultStatusRes),
                isMuted = false,
            )
        }

    fun readChannels(context: Context): List<NotificationChannelStatus> {
        val manager =
            runCatching { context.getSystemService(NotificationManager::class.java) }.getOrNull()
                ?: return defaultChannels(context)

        return categoryChannelRes.map { (id, titleRes) ->
            val title = context.getString(titleRes)
            readChannelStatus(
                context = context,
                manager = manager,
                channelId = id,
                title = title,
                defaultSilent = id == CHANNEL_PROMOTIONS,
            )
        }
    }

    fun readSimSlotChannels(
        context: Context,
        activeSims: List<ActiveSimSlot>,
    ): List<NotificationChannelStatus> {
        if (activeSims.isEmpty()) return emptyList()
        val manager = runCatching { context.getSystemService(NotificationManager::class.java) }.getOrNull()
        return activeSims
            .sortedBy { it.simSlotIndex }
            .distinctBy { it.slotNumber }
            .mapNotNull { sim ->
                val channelId = NotificationChannelRouter.simSlotChannelId(sim.slotNumber) ?: return@mapNotNull null
                val title =
                    NotificationChannelSupport.buildSimSlotChannelDisplayName(
                        context = context,
                        slotNumber = sim.slotNumber,
                        carrierLabel = sim.carrierName.ifBlank { sim.displayName },
                    )
                if (manager == null) {
                    NotificationChannelStatus(
                        channelId = channelId,
                        title = title,
                        statusLabel = context.getString(R.string.settings_notification_status_alerting),
                        isMuted = false,
                    )
                } else {
                    readChannelStatus(
                        context = context,
                        manager = manager,
                        channelId = channelId,
                        title = title,
                        defaultSilent = false,
                    )
                }
            }
    }

    private fun readChannelStatus(
        context: Context,
        manager: NotificationManager,
        channelId: String,
        title: String,
        defaultSilent: Boolean,
    ): NotificationChannelStatus {
        val channel = runCatching { manager.getNotificationChannel(channelId) }.getOrNull()
        if (channel == null) {
            val defaultStatusRes =
                if (defaultSilent) {
                    R.string.settings_notification_status_silent
                } else {
                    R.string.settings_notification_status_alerting
                }
            return NotificationChannelStatus(
                channelId = channelId,
                title = title,
                statusLabel = context.getString(defaultStatusRes),
                isMuted = false,
            )
        }
        return when (channel.importance) {
            NotificationManager.IMPORTANCE_NONE ->
                NotificationChannelStatus(
                    channelId = channelId,
                    title = title,
                    statusLabel = context.getString(R.string.settings_notification_status_muted),
                    isMuted = true,
                )

            NotificationManager.IMPORTANCE_MIN,
            NotificationManager.IMPORTANCE_LOW,
            ->
                NotificationChannelStatus(
                    channelId = channelId,
                    title = title,
                    statusLabel = context.getString(R.string.settings_notification_status_silent),
                    isMuted = false,
                )

            else ->
                NotificationChannelStatus(
                    channelId = channelId,
                    title = title,
                    statusLabel = context.getString(R.string.settings_notification_status_alerting),
                    isMuted = false,
                )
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
