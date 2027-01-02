package com.mysmsapp.privatesms.core.notifications

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.DirectBootTriggerEntry
import com.mysmsapp.privatesms.core.model.PendingIntentRequestCodes
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Privacy-safe notification dispatcher for Direct Boot pre-unlock alerts, post-unlock reminder
 * hydration, and scheduled SMS delivery outcomes.
 *
 * Enforces [NotificationChannelsContract] channel IDs (`reminders`, `bills`,
 * `scheduled_messages`, `failed_messages`), `VISIBILITY_PRIVATE` lock-screen redaction
 * (`SECURITY.md:L68`), Whole-App Lock redaction, Finance Lock redaction for bill reminders,
 * and [NotificationPreviewPrivacyMode] non-message alert redaction (`SHOW_SENDER_ONLY` and
 * `HIDE_SENDER_AND_CONTENT`) with fail-closed fallback.
 */
@Singleton
class ScheduleNotificationHelper private constructor(
    private val context: Context,
    private val vaultAuthSessionManagerProvider: (() -> VaultAuthSessionManager?)?,
    private val financeAuthSessionManagerProvider: (() -> FinanceAuthSessionManager?)?,
    private val previewPreferencesStoreProvider: (() -> NotificationPreviewPreferencesStore?)?,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        vaultAuthSessionManager: Lazy<VaultAuthSessionManager>,
        financeAuthSessionManager: Lazy<FinanceAuthSessionManager>,
        previewPreferencesStore: Lazy<NotificationPreviewPreferencesStore>,
    ) : this(
        context = context,
        vaultAuthSessionManagerProvider = { vaultAuthSessionManager.get() },
        financeAuthSessionManagerProvider = { financeAuthSessionManager.get() },
        previewPreferencesStoreProvider = { previewPreferencesStore.get() },
    )

    constructor(
        context: Context,
        vaultAuthSessionManager: Lazy<VaultAuthSessionManager>,
        previewPreferencesStore: Lazy<NotificationPreviewPreferencesStore>,
    ) : this(
        context = context,
        vaultAuthSessionManagerProvider = { vaultAuthSessionManager.get() },
        financeAuthSessionManagerProvider = null,
        previewPreferencesStoreProvider = { previewPreferencesStore.get() },
    )

    @JvmOverloads
    constructor(
        context: Context,
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
        previewPreferencesStore: NotificationPreviewPreferencesStore? = null,
        financeAuthSessionManager: FinanceAuthSessionManager? = null,
    ) : this(
        context = context,
        vaultAuthSessionManagerProvider = vaultAuthSessionManager?.let { manager -> { manager } },
        financeAuthSessionManagerProvider = financeAuthSessionManager?.let { manager -> { manager } },
        previewPreferencesStoreProvider = previewPreferencesStore?.let { store -> { store } },
    )

    private val isWholeAppLocked: Boolean
        get() = NotificationPrivacyLockSupport.isWholeAppLocked(vaultAuthSessionManagerProvider)

    private val isFinanceLocked: Boolean
        get() = NotificationPrivacyLockSupport.isFinanceLocked(financeAuthSessionManagerProvider)

    private suspend fun resolvePreviewPrivacyMode(): NotificationPreviewPrivacyMode =
        NotificationPreviewPrivacyModeResolver.resolveSuspendFailClosed(
            provider = previewPreferencesStoreProvider,
            stores = null,
        )

    fun ensureChannelsRegistered() {
        NotificationChannelSupport.ensureChannelsRegistered(context)
    }

    fun cancelActiveBillReminderNotifications() {
        cancelActiveBillReminderNotifications(context)
    }

    /**
     * Cancels any posted pre-unlock or hydrated notifications associated with the given reminder
     * schedule IDs across all reminder [DirectBootItemType] variants.
     */
    fun cancelReminderNotifications(scheduleIds: Collection<String>) {
        if (scheduleIds.isEmpty()) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val reminderTypes =
            listOf(
                DirectBootItemType.TRAVEL_REMINDER,
                DirectBootItemType.BILL_REMINDER,
                DirectBootItemType.CUSTOM_REMINDER,
            )
        for (scheduleId in scheduleIds) {
            if (scheduleId.isBlank()) continue
            val canonicalId = scheduleId.lowercase()
            for (itemType in reminderTypes) {
                val notificationId =
                    PendingIntentRequestCodes.forNotification(
                        itemType = itemType,
                        scheduleUuid = canonicalId,
                    )
                runCatching { manager.cancel(notificationId) }
            }
        }
    }

    /**
     * Fires a redacted pre-unlock notification during Direct Boot (`!UserManager.isUserUnlocked`)
     * containing ZERO message bodies, phone numbers, sender headers, PNRs, or currency amounts.
     */
    fun postPreUnlockRedactedAlert(entry: DirectBootTriggerEntry): Boolean {
        ensureChannelsRegistered()
        if (!NotificationChannelSupport.canPostNotifications(context)) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false

        val channelId = channelIdForDirectBootType(entry.itemType)
        val (title, body) =
            when (entry.itemType) {
                DirectBootItemType.TRAVEL_REMINDER ->
                    context.getString(R.string.notification_direct_boot_travel_title) to
                        context.getString(R.string.notification_direct_boot_travel_body)
                DirectBootItemType.BILL_REMINDER ->
                    context.getString(R.string.notification_direct_boot_bill_title) to
                        context.getString(R.string.notification_direct_boot_bill_body)
                DirectBootItemType.CUSTOM_REMINDER ->
                    context.getString(R.string.notification_direct_boot_custom_title) to
                        context.getString(R.string.notification_direct_boot_custom_body)
                DirectBootItemType.SCHEDULED_SMS ->
                    context.getString(R.string.notification_direct_boot_scheduled_sms_title) to
                        context.getString(R.string.notification_direct_boot_scheduled_sms_body)
            }

        val notificationId =
            PendingIntentRequestCodes.forNotification(
                itemType = entry.itemType,
                scheduleUuid = entry.scheduleUuid,
            )
        val destination =
            if (entry.itemType == DirectBootItemType.SCHEDULED_SMS) {
                NotificationActionContract.DESTINATION_SCHEDULER
            } else {
                NotificationActionContract.DESTINATION_REMINDERS
            }
        val redactedNotification =
            NotificationCompat
                .Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(title)
                .setContentText(body)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setAutoCancel(true)
                .apply {
                    NotificationLaunchIntentSupport
                        .buildDestinationLaunchPendingIntent(
                            context = context,
                            requestCode = notificationId,
                            destination = destination,
                        )?.let { setContentIntent(it) }
                }.build()

        manager.notify(notificationId, redactedNotification)
        return true
    }

    /**
     * Replaces a pre-unlock redacted alert (or posts a new unlocked alert) with full reminder
     * details once `ACTION_USER_UNLOCKED` makes SQLCipher storage available, while preserving
     * a redacted `publicVersion` for lock-screen privacy.
     */
    @Suppress("LongMethod", "LongParameterList")
    suspend fun postHydratedReminderAlert(
        scheduleId: String,
        reminderType: ReminderType,
        title: String,
        subtitle: String,
        reminderId: String? = null,
        snoozeDurationMillis: Long = NotificationActionContract.DEFAULT_REMINDER_SNOOZE_MILLIS,
        conversationThreadId: Long? = null,
        conversationSender: String? = null,
    ): Boolean {
        ensureChannelsRegistered()
        if (!NotificationChannelSupport.canPostNotifications(context)) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false

        val directBootType = reminderType.toDirectBootItemType()
        val channelId = channelIdForDirectBootType(directBootType)
        val notificationId =
            PendingIntentRequestCodes.forNotification(
                itemType = directBootType,
                scheduleUuid = scheduleId,
            )

        val shouldRedact =
            shouldRedactHydratedReminder(
                reminderType = reminderType,
                isWholeAppLocked = isWholeAppLocked,
                isFinanceLocked = isFinanceLocked,
                previewPrivacyMode = resolvePreviewPrivacyMode(),
            )
        val redactedTitle =
            if (reminderType == ReminderType.BILL) {
                context.getString(R.string.notification_redacted_bill_reminder_title)
            } else {
                context.getString(R.string.notification_redacted_upcoming_reminder_title)
            }
        val redactedBody = context.getString(R.string.notification_redacted_reminder_body)
        val redactedPublicVersion =
            NotificationCompat
                .Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(redactedTitle)
                .setContentText(redactedBody)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .build()

        val effectiveReminderId = reminderId?.takeIf { it.isNotBlank() } ?: scheduleId
        val contentIntent =
            buildHydratedReminderContentIntent(
                context = context,
                notificationId = notificationId,
                shouldRedact = shouldRedact,
                conversationThreadId = conversationThreadId,
                conversationSender = conversationSender,
            )
        val privateNotification =
            NotificationCompat
                .Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(if (shouldRedact) redactedTitle else title)
                .setContentText(if (shouldRedact) redactedBody else subtitle)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(redactedPublicVersion)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setAutoCancel(true)
                .apply {
                    contentIntent?.let { setContentIntent(it) }
                    if (!shouldRedact && effectiveReminderId.isNotBlank()) {
                        val effectiveSnoozeDurationMillis =
                            NotificationActionContract.resolveSnoozeDurationMillis(snoozeDurationMillis)
                        val snoozeActionLabel =
                            formatSnoozeActionLabel(
                                context = context,
                                snoozeDurationMillis = effectiveSnoozeDurationMillis,
                            )
                        addAction(
                            buildBroadcastAction(
                                context = context,
                                action = NotificationActionContract.ACTION_SNOOZE_REMINDER,
                                label = snoozeActionLabel,
                                iconRes = android.R.drawable.ic_popup_reminder,
                                notificationId = notificationId,
                                salt = ACTION_SALT_SNOOZE_REMINDER,
                                scheduleId = scheduleId,
                                reminderId = effectiveReminderId,
                                reminderType = reminderType,
                                snoozeDurationMillis = effectiveSnoozeDurationMillis,
                            ),
                        )
                        val completionLabel =
                            if (reminderType == ReminderType.BILL) {
                                context.getString(R.string.notification_action_mark_paid)
                            } else {
                                context.getString(R.string.notification_action_mark_done)
                            }
                        addAction(
                            buildBroadcastAction(
                                context = context,
                                action = NotificationActionContract.ACTION_MARK_REMINDER_DONE,
                                label = completionLabel,
                                iconRes = android.R.drawable.ic_menu_agenda,
                                notificationId = notificationId,
                                salt = ACTION_SALT_MARK_REMINDER_DONE,
                                scheduleId = scheduleId,
                                reminderId = effectiveReminderId,
                                reminderType = reminderType,
                            ),
                        )
                        if (reminderType == ReminderType.BILL) {
                            addAction(
                                buildPayBillAction(
                                    context = context,
                                    notificationId = notificationId,
                                    salt = ACTION_SALT_PAY_BILL,
                                ),
                            )
                        }
                    }
                }.build()

        manager.notify(notificationId, privateNotification)
        return true
    }

    @Suppress("LongMethod")
    suspend fun postScheduledSmsOutcomeAlert(
        scheduleUuid: String,
        succeeded: Boolean,
        summaryText: String,
        isVaultedConversation: Boolean,
    ): Boolean {
        val notificationId =
            PendingIntentRequestCodes.forNotification(
                itemType = DirectBootItemType.SCHEDULED_SMS,
                scheduleUuid = scheduleUuid,
            )
        if (isVaultedConversation) {
            runCatching {
                context.getSystemService(NotificationManager::class.java)?.cancel(notificationId)
            }
            return false
        }
        ensureChannelsRegistered()
        if (!NotificationChannelSupport.canPostNotifications(context)) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false

        val shouldRedact =
            isWholeAppLocked ||
                resolvePreviewPrivacyMode().redactsNonMessageAlertDetails
        val channelId = if (succeeded) CHANNEL_SCHEDULED_MESSAGES else CHANNEL_FAILED_MESSAGES
        val outcomeTitle =
            if (succeeded) {
                context.getString(R.string.notification_scheduled_sent_title)
            } else {
                context.getString(R.string.notification_scheduled_attention_title)
            }
        val redactedBody = context.getString(R.string.notification_redacted_scheduled_body)
        val publicFallback =
            NotificationCompat
                .Builder(context, channelId)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(outcomeTitle)
                .setContentText(redactedBody)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .build()

        val notification =
            NotificationCompat
                .Builder(context, channelId)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(outcomeTitle)
                .setContentText(if (shouldRedact) redactedBody else summaryText)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicFallback)
                .setAutoCancel(true)
                .apply {
                    NotificationLaunchIntentSupport
                        .buildDestinationLaunchPendingIntent(
                            context = context,
                            requestCode = notificationId,
                            destination = NotificationActionContract.DESTINATION_SCHEDULER,
                        )?.let { setContentIntent(it) }
                    if (!shouldRedact && !succeeded && scheduleUuid.isNotBlank()) {
                        addAction(
                            buildBroadcastAction(
                                context = context,
                                action = NotificationActionContract.ACTION_RETRY_SCHEDULED_SMS,
                                label = context.getString(R.string.notification_action_retry),
                                iconRes = android.R.drawable.ic_popup_sync,
                                notificationId = notificationId,
                                salt = ACTION_SALT_RETRY_SCHEDULED_SMS,
                                scheduleId = scheduleUuid,
                            ),
                        )
                    }
                }.build()

        manager.notify(notificationId, notification)
        return true
    }

    @Suppress("LongMethod")
    suspend fun postScheduledSmsConfirmationAlert(
        scheduleUuid: String,
        recipientDisplayName: String,
        bodyPreview: String,
        isVaultedConversation: Boolean,
        snoozeDurationMillis: Long = NotificationActionContract.DEFAULT_SCHEDULED_SMS_SNOOZE_MILLIS,
    ): Boolean {
        val notificationId =
            PendingIntentRequestCodes.forNotification(
                itemType = DirectBootItemType.SCHEDULED_SMS,
                scheduleUuid = scheduleUuid,
            )
        if (isVaultedConversation) {
            runCatching {
                context.getSystemService(NotificationManager::class.java)?.cancel(notificationId)
            }
            return false
        }
        ensureChannelsRegistered()
        if (!NotificationChannelSupport.canPostNotifications(context)) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false

        val shouldRedact =
            isWholeAppLocked ||
                resolvePreviewPrivacyMode().redactsNonMessageAlertDetails
        val redactedTitle = context.getString(R.string.notification_scheduled_confirmation_title)
        val redactedBody = context.getString(R.string.notification_redacted_scheduled_confirmation_body)
        val trimmedRecipient = recipientDisplayName.trim()
        val unredactedTitle =
            if (trimmedRecipient.isNotEmpty()) {
                context.getString(R.string.notification_scheduled_confirmation_to_title, trimmedRecipient)
            } else {
                redactedTitle
            }
        val unredactedBody =
            bodyPreview.trim().ifEmpty {
                context.getString(R.string.notification_scheduled_confirmation_empty_body)
            }

        val publicFallback =
            NotificationCompat
                .Builder(context, CHANNEL_SCHEDULED_MESSAGES)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(redactedTitle)
                .setContentText(redactedBody)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .build()

        val notification =
            NotificationCompat
                .Builder(context, CHANNEL_SCHEDULED_MESSAGES)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(if (shouldRedact) redactedTitle else unredactedTitle)
                .setContentText(if (shouldRedact) redactedBody else unredactedBody)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicFallback)
                .setAutoCancel(true)
                .apply {
                    NotificationLaunchIntentSupport
                        .buildDestinationLaunchPendingIntent(
                            context = context,
                            requestCode = notificationId,
                            destination = NotificationActionContract.DESTINATION_SCHEDULER,
                        )?.let { setContentIntent(it) }
                    if (!shouldRedact && scheduleUuid.isNotBlank()) {
                        val effectiveSnoozeMillis =
                            NotificationActionContract.resolveSnoozeDurationMillis(snoozeDurationMillis)
                        addAction(
                            buildBroadcastAction(
                                context = context,
                                action = NotificationActionContract.ACTION_CONFIRM_SCHEDULED_SMS,
                                label = context.getString(R.string.notification_action_send_now),
                                iconRes = android.R.drawable.ic_menu_send,
                                notificationId = notificationId,
                                salt = ACTION_SALT_CONFIRM_SCHEDULED_SMS,
                                scheduleId = scheduleUuid,
                            ),
                        )
                        addAction(
                            buildBroadcastAction(
                                context = context,
                                action = NotificationActionContract.ACTION_SNOOZE_SCHEDULED_SMS,
                                label = formatSnoozeActionLabel(context, effectiveSnoozeMillis),
                                iconRes = android.R.drawable.ic_popup_reminder,
                                notificationId = notificationId,
                                salt = ACTION_SALT_SNOOZE_SCHEDULED_SMS,
                                scheduleId = scheduleUuid,
                                snoozeDurationMillis = effectiveSnoozeMillis,
                            ),
                        )
                        addAction(
                            buildBroadcastAction(
                                context = context,
                                action = NotificationActionContract.ACTION_CANCEL_SCHEDULED_SMS,
                                label = context.getString(R.string.notification_action_cancel),
                                iconRes = android.R.drawable.ic_menu_close_clear_cancel,
                                notificationId = notificationId,
                                salt = ACTION_SALT_CANCEL_SCHEDULED_SMS,
                                scheduleId = scheduleUuid,
                            ),
                        )
                    }
                }.build()

        manager.notify(notificationId, notification)
        return true
    }

    fun cancelScheduledSmsAlert(scheduleUuid: String) {
        val trimmed = scheduleUuid.trim()
        if (trimmed.isEmpty()) return
        val notificationId =
            runCatching {
                PendingIntentRequestCodes.forNotification(
                    itemType = DirectBootItemType.SCHEDULED_SMS,
                    scheduleUuid = trimmed,
                )
            }.getOrNull() ?: return
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.cancel(notificationId)
        }
    }

    fun channelIdForDirectBootType(itemType: DirectBootItemType): String =
        when (itemType) {
            DirectBootItemType.TRAVEL_REMINDER,
            DirectBootItemType.CUSTOM_REMINDER,
            -> CHANNEL_REMINDERS
            DirectBootItemType.BILL_REMINDER -> CHANNEL_BILLS
            DirectBootItemType.SCHEDULED_SMS -> CHANNEL_SCHEDULED_MESSAGES
        }

    companion object {
        const val CHANNEL_REMINDERS = "reminders"
        const val CHANNEL_BILLS = "bills"
        const val CHANNEL_SCHEDULED_MESSAGES = "scheduled_messages"
        const val CHANNEL_FAILED_MESSAGES = "failed_messages"
        private const val ACTION_SALT_SNOOZE_REMINDER = 11
        private const val ACTION_SALT_MARK_REMINDER_DONE = 12
        private const val ACTION_SALT_RETRY_SCHEDULED_SMS = 13
        private const val ACTION_SALT_PAY_BILL = 14
        private const val ACTION_SALT_CONFIRM_SCHEDULED_SMS = 15
        private const val ACTION_SALT_SNOOZE_SCHEDULED_SMS = 16
        private const val ACTION_SALT_CANCEL_SCHEDULED_SMS = 17

        fun cancelActiveBillReminderNotifications(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val activeBillNotifications =
                runCatching {
                    manager.activeNotifications
                        .filter { sbn -> sbn.notification.channelId == CHANNEL_BILLS }
                        .map { sbn -> sbn.tag to sbn.id }
                }.getOrDefault(emptyList())
            for ((tag, id) in activeBillNotifications) {
                if (tag != null) {
                    manager.cancel(tag, id)
                } else {
                    manager.cancel(id)
                }
            }
        }
    }
}

private fun shouldRedactHydratedReminder(
    reminderType: ReminderType,
    isWholeAppLocked: Boolean,
    isFinanceLocked: Boolean,
    previewPrivacyMode: NotificationPreviewPrivacyMode,
): Boolean =
    isWholeAppLocked ||
        (reminderType == ReminderType.BILL && isFinanceLocked) ||
        previewPrivacyMode.redactsNonMessageAlertDetails

private fun buildHydratedReminderContentIntent(
    context: Context,
    notificationId: Int,
    shouldRedact: Boolean,
    conversationThreadId: Long?,
    conversationSender: String?,
): PendingIntent? {
    val validConversationThreadId = conversationThreadId?.takeIf { it > 0L }
    val trimmedConversationSender = conversationSender?.trim()?.takeIf { it.isNotEmpty() }
    val hasConversationTarget = validConversationThreadId != null || trimmedConversationSender != null
    return if (!shouldRedact && hasConversationTarget) {
        NotificationLaunchIntentSupport.buildLaunchPendingIntent(
            context = context,
            requestCode = notificationId,
        ) {
            putExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, true)
            if (trimmedConversationSender != null) {
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER, trimmedConversationSender)
            }
            putExtra(
                NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID,
                validConversationThreadId ?: -1L,
            )
        }
    } else {
        NotificationLaunchIntentSupport.buildDestinationLaunchPendingIntent(
            context = context,
            requestCode = notificationId,
            destination = NotificationActionContract.DESTINATION_REMINDERS,
        )
    }
}

private fun buildPayBillAction(
    context: Context,
    notificationId: Int,
    salt: Int,
): NotificationCompat.Action {
    val upiIntent =
        Intent(Intent.ACTION_VIEW, NotificationActionContract.BILL_PAY_UPI_URI.toUri()).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
    val payIntent =
        if (runCatching { upiIntent.resolveActivity(context.packageManager) }.getOrNull() != null) {
            upiIntent
        } else {
            Intent(Intent.ACTION_VIEW, NotificationActionContract.BILL_PAY_WEB_FALLBACK_URL.toUri()).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
        }
    val pendingIntent =
        PendingIntent.getActivity(
            context,
            NotificationChannelSupport.requestCodeForAction(notificationId, salt),
            payIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    return NotificationCompat.Action
        .Builder(
            android.R.drawable.ic_menu_send,
            context.getString(R.string.notification_action_pay_bill),
            pendingIntent,
        ).setShowsUserInterface(true)
        .build()
}

@Suppress("LongParameterList")
private fun buildBroadcastAction(
    context: Context,
    action: String,
    label: String,
    iconRes: Int,
    notificationId: Int,
    salt: Int,
    scheduleId: String,
    reminderId: String? = null,
    reminderType: ReminderType? = null,
    snoozeDurationMillis: Long? = null,
): NotificationCompat.Action {
    val intent =
        Intent(action).apply {
            component =
                ComponentName(
                    context.packageName,
                    NotificationActionContract.ACTION_RECEIVER_CLASS_NAME,
                )
            if (!reminderId.isNullOrBlank()) {
                putExtra(NotificationActionContract.EXTRA_REMINDER_ID, reminderId)
            }
            if (reminderType != null) {
                putExtra(NotificationActionContract.EXTRA_REMINDER_TYPE, reminderType.name)
            }
            if (snoozeDurationMillis != null) {
                putExtra(NotificationActionContract.EXTRA_SNOOZE_DURATION_MILLIS, snoozeDurationMillis)
            }
            putExtra(NotificationActionContract.EXTRA_SCHEDULE_UUID, scheduleId)
            putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
        }
    val pendingIntent =
        PendingIntent.getBroadcast(
            context,
            NotificationChannelSupport.requestCodeForAction(notificationId, salt),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    return NotificationCompat.Action
        .Builder(iconRes, label, pendingIntent)
        .setShowsUserInterface(false)
        .build()
}
