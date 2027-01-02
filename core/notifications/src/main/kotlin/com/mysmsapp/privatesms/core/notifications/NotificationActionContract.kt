package com.mysmsapp.privatesms.core.notifications

/**
 * Shared notification grouping, quick-action broadcast, and conversation deep-link constants.
 *
 * Lives in `:core:notifications` so both `:core:notifications` (which constructs PendingIntents
 * with an explicit component name) and `:core:telephony` / `:app` (which handle broadcasts and
 * deep-link navigation) share one source of truth without introducing a circular Gradle dependency.
 */
object NotificationActionContract {
    const val GROUP_KEY_INCOMING_MESSAGES = "com.mysmsapp.privatesms.GROUP_INCOMING_MESSAGES"
    const val GROUP_SUMMARY_NOTIFICATION_ID = 100
    const val DISCREET_VAULT_NOTIFICATION_ID = 101

    const val ACTION_RECEIVER_CLASS_NAME =
        "com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionReceiver"
    const val BUBBLE_ACTIVITY_CLASS_NAME =
        "com.mysmsapp.privatesms.BubbleConversationActivity"

    const val ACTION_REPLY = "com.mysmsapp.privatesms.action.NOTIFICATION_REPLY"
    const val ACTION_MARK_AS_READ = "com.mysmsapp.privatesms.action.NOTIFICATION_MARK_AS_READ"
    const val ACTION_MARK_ALL_AS_READ = "com.mysmsapp.privatesms.action.NOTIFICATION_MARK_ALL_AS_READ"
    const val ACTION_DELETE = "com.mysmsapp.privatesms.action.NOTIFICATION_DELETE"
    const val ACTION_DISMISS_NOTIFICATION = "com.mysmsapp.privatesms.action.NOTIFICATION_DISMISS"
    const val ACTION_COPY_OTP = "com.mysmsapp.privatesms.action.NOTIFICATION_COPY_OTP"
    const val ACTION_COPY_AND_DELETE_OTP = "com.mysmsapp.privatesms.action.NOTIFICATION_COPY_AND_DELETE_OTP"
    const val ACTION_BLOCK_SENDER = "com.mysmsapp.privatesms.action.NOTIFICATION_BLOCK_SENDER"
    const val ACTION_MUTE_CONVERSATION = "com.mysmsapp.privatesms.action.NOTIFICATION_MUTE_CONVERSATION"
    const val ACTION_SNOOZE_CONVERSATION = "com.mysmsapp.privatesms.action.NOTIFICATION_SNOOZE_CONVERSATION"
    const val ACTION_ARCHIVE_CONVERSATION = "com.mysmsapp.privatesms.action.NOTIFICATION_ARCHIVE_CONVERSATION"
    const val ACTION_SNOOZE_REMINDER = "com.mysmsapp.privatesms.action.NOTIFICATION_SNOOZE_REMINDER"
    const val ACTION_MARK_REMINDER_DONE = "com.mysmsapp.privatesms.action.NOTIFICATION_MARK_REMINDER_DONE"
    const val ACTION_MARK_BILL_PAID = "com.mysmsapp.privatesms.action.NOTIFICATION_MARK_BILL_PAID"
    const val ACTION_PAY_BILL = "com.mysmsapp.privatesms.action.NOTIFICATION_PAY_BILL"
    const val ACTION_RETRY_SCHEDULED_SMS = "com.mysmsapp.privatesms.action.NOTIFICATION_RETRY_SCHEDULED_SMS"
    const val ACTION_CONFIRM_SCHEDULED_SMS = "com.mysmsapp.privatesms.action.NOTIFICATION_CONFIRM_SCHEDULED_SMS"
    const val ACTION_SNOOZE_SCHEDULED_SMS = "com.mysmsapp.privatesms.action.NOTIFICATION_SNOOZE_SCHEDULED_SMS"
    const val ACTION_CANCEL_SCHEDULED_SMS = "com.mysmsapp.privatesms.action.NOTIFICATION_CANCEL_SCHEDULED_SMS"
    const val ACTION_RETRY_FAILED_SMS = "com.mysmsapp.privatesms.action.NOTIFICATION_RETRY_FAILED_SMS"

    const val KEY_TEXT_REPLY = "com.mysmsapp.privatesms.extra.KEY_TEXT_REPLY"

    const val EXTRA_SENDER = "com.mysmsapp.privatesms.extra.NOTIFICATION_SENDER"
    const val EXTRA_DISPLAY_TITLE = "com.mysmsapp.privatesms.extra.NOTIFICATION_DISPLAY_TITLE"
    const val EXTRA_THREAD_ID = "com.mysmsapp.privatesms.extra.NOTIFICATION_THREAD_ID"
    const val EXTRA_SUB_ID = "com.mysmsapp.privatesms.extra.NOTIFICATION_SUB_ID"
    const val EXTRA_NOTIFICATION_ID = "com.mysmsapp.privatesms.extra.NOTIFICATION_ID"
    const val EXTRA_OTP_CODE = "com.mysmsapp.privatesms.extra.NOTIFICATION_OTP_CODE"
    const val EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS = "com.mysmsapp.privatesms.extra.CLIPBOARD_AUTO_CLEAR_SECONDS"
    const val EXTRA_OTP_RECEIVED_AT_EPOCH_MS = "com.mysmsapp.privatesms.extra.OTP_RECEIVED_AT_EPOCH_MS"
    const val EXTRA_OTP_EXPIRES_AT_EPOCH_MS = "com.mysmsapp.privatesms.extra.OTP_EXPIRES_AT_EPOCH_MS"
    const val EXTRA_MESSAGE_URI = "com.mysmsapp.privatesms.extra.NOTIFICATION_MESSAGE_URI"
    const val EXTRA_SCHEDULE_UUID = "com.mysmsapp.privatesms.extra.NOTIFICATION_SCHEDULE_UUID"
    const val EXTRA_REMINDER_ID = "com.mysmsapp.privatesms.extra.NOTIFICATION_REMINDER_ID"
    const val EXTRA_REMINDER_TYPE = "com.mysmsapp.privatesms.extra.NOTIFICATION_REMINDER_TYPE"
    const val EXTRA_SNOOZE_DURATION_MILLIS = "com.mysmsapp.privatesms.extra.NOTIFICATION_SNOOZE_DURATION_MILLIS"
    const val EXTRA_MUTE_DURATION_MILLIS = "com.mysmsapp.privatesms.extra.NOTIFICATION_MUTE_DURATION_MILLIS"
    const val EXTRA_MARK_ALL_THREAD_IDS = "com.mysmsapp.privatesms.extra.NOTIFICATION_MARK_ALL_THREAD_IDS"
    const val EXTRA_MARK_ALL_SENDERS = "com.mysmsapp.privatesms.extra.NOTIFICATION_MARK_ALL_SENDERS"
    const val EXTRA_MARK_ALL_NOTIFICATION_IDS = "com.mysmsapp.privatesms.extra.NOTIFICATION_MARK_ALL_NOTIFICATION_IDS"

    const val EXTRA_OPEN_CONVERSATION = "com.mysmsapp.privatesms.extra.OPEN_CONVERSATION"
    const val EXTRA_CONVERSATION_SENDER = "com.mysmsapp.privatesms.extra.CONVERSATION_SENDER"
    const val EXTRA_CONVERSATION_THREAD_ID = "com.mysmsapp.privatesms.extra.CONVERSATION_THREAD_ID"
    const val EXTRA_NOTIFICATION_DESTINATION = "com.mysmsapp.privatesms.extra.NOTIFICATION_DESTINATION"

    const val DESTINATION_REMINDERS = "reminders"
    const val DESTINATION_SCHEDULER = "scheduler"
    const val DESTINATION_PASSBOOK = "passbook"
    const val DESTINATION_PASSBOOK_ADD_CASH = "passbook_add_cash"
    const val DESTINATION_VAULT_DISCREET = "vault_discreet"
    const val DESTINATION_BACKUP_SETTINGS = "backup_settings"

    const val DEFAULT_CLIPBOARD_AUTO_CLEAR_SECONDS = 0
    const val DEFAULT_OTP_EXPIRY_MINUTES = 10
    const val DEFAULT_OTP_EXPIRY_MILLIS = DEFAULT_OTP_EXPIRY_MINUTES * 60L * 1000L
    const val DEFAULT_REMINDER_SNOOZE_MILLIS = 60L * 60L * 1000L
    const val DEFAULT_SCHEDULED_SMS_SNOOZE_MILLIS = 15L * 60L * 1000L
    const val MIN_REMINDER_SNOOZE_MILLIS = 60_000L
    const val MAX_REMINDER_SNOOZE_MILLIS = 7L * 24L * 60L * 60L * 1000L
    const val BILL_PAY_UPI_URI = "upi://pay"
    const val BILL_PAY_WEB_FALLBACK_URL = "https://www.bharatbillpay.com/"

    fun resolveSnoozeDurationMillis(requestedDurationMillis: Long): Long =
        if (requestedDurationMillis in MIN_REMINDER_SNOOZE_MILLIS..MAX_REMINDER_SNOOZE_MILLIS) {
            requestedDurationMillis
        } else {
            DEFAULT_REMINDER_SNOOZE_MILLIS
        }

    fun resolveShadeMuteDurationMillis(requestedDurationMillis: Long): Long =
        if (
            requestedDurationMillis in
            NotificationShadeMuteDuration.MIN_DURATION_MILLIS..NotificationShadeMuteDuration.MAX_DURATION_MILLIS
        ) {
            requestedDurationMillis
        } else {
            NotificationShadeMuteDuration.DEFAULT.durationMillis
        }

    const val METADATA_KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS = "otp_clipboard_auto_clear_seconds"
    const val METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE = "notification_preview_privacy_mode"
    const val METADATA_KEY_HIDE_NOTIFICATION_PREVIEWS = "notification_hide_sensitive_previews"
    const val METADATA_KEY_DISCREET_VAULT_NOTIFICATIONS_ENABLED = "vault_discreet_notifications_enabled"
    const val METADATA_KEY_DISCREET_VAULT_NOTIFICATION_LABEL = "vault_discreet_notification_label"
    const val METADATA_KEY_REPEAT_UNREAD_INTERVAL_MINUTES = "notification_repeat_unread_interval_minutes"
    const val METADATA_KEY_REPEAT_UNREAD_MAX_COUNT = "notification_repeat_unread_max_count"
    const val METADATA_KEY_PER_SIM_NOTIFICATION_CHANNELS_ENABLED = "notification_per_sim_channels_enabled"
    const val METADATA_KEY_CONVERSATION_REPEAT_INTERVAL_PREFIX = "chat_repeat_interval_minutes:"
    const val METADATA_KEY_QUIET_HOURS_ENABLED = "notification_quiet_hours_enabled"
    const val METADATA_KEY_QUIET_HOURS_START_MINUTES = "notification_quiet_hours_start_minutes"
    const val METADATA_KEY_QUIET_HOURS_END_MINUTES = "notification_quiet_hours_end_minutes"
    const val METADATA_KEY_QUIET_HOURS_DAYS_CSV = "notification_quiet_hours_days_csv"
    const val METADATA_KEY_QUIET_HOURS_DELIVERY_MODE = "notification_quiet_hours_delivery_mode"
    const val METADATA_KEY_QUIET_HOURS_ALLOW_OTP = "notification_quiet_hours_allow_otp"
    const val METADATA_KEY_QUIET_HOURS_ALLOW_VIP = "notification_quiet_hours_allow_vip"
    const val METADATA_KEY_NOTIFICATION_ACTION_SLOT_1 = "notification_action_slot_1"
    const val METADATA_KEY_NOTIFICATION_ACTION_SLOT_2 = "notification_action_slot_2"
    const val METADATA_KEY_NOTIFICATION_ACTION_SLOT_3 = "notification_action_slot_3"
    const val METADATA_KEY_NOTIFICATION_SHADE_MUTE_DURATION = "notification_shade_mute_duration"
    const val METADATA_KEY_NOTIFICATION_SHADE_SNOOZE_DURATION = "notification_shade_snooze_duration"
    const val DEFAULT_QUIET_HOURS_START_MINUTES = 22 * 60
    const val DEFAULT_QUIET_HOURS_END_MINUTES = 7 * 60
    const val DEFAULT_REPEAT_UNREAD_INTERVAL_MINUTES = 0
    const val DEFAULT_REPEAT_UNREAD_MAX_COUNT = 3
    val REPEAT_UNREAD_INTERVAL_PRESET_MINUTES: List<Int> = listOf(0, 2, 5, 10, 15)
    val REPEAT_UNREAD_MAX_COUNT_PRESETS: List<Int> = listOf(1, 2, 3, 5)
    const val SECURITY_PREFS_NAME = "privatesms_app_security_prefs"
}

/**
 * Optional OTP notification metadata carrying opt-in clipboard auto-clear delay and OTP expiry
 * timestamps (`SPEC.md` Section 4.4).
 *
 * @property clipboardAutoClearSeconds Opt-in delay in seconds before clearing a copied OTP from
 * the clipboard (`0` disables auto-clear by default when no persisted preference is configured).
 * @property otpExpiryDurationMillis Duration in milliseconds after which the OTP expires
 * (defaults to 10 minutes per `SPEC.md` Section 4.4). Set to `0L` to omit expiry metadata.
 * @property receivedAtEpochMs Optional receipt timestamp in epoch millis; defaults to dispatch time.
 * @property clipboardAutoClearExplicitlyConfigured Tracks whether [clipboardAutoClearSeconds] was
 * explicitly configured by the caller rather than left at the default `0` sentinel so dispatchers
 * can honor persisted user settings when metadata is omitted or partially specified.
 */
data class OtpNotificationMetadata(
    val clipboardAutoClearSeconds: Int = NotificationActionContract.DEFAULT_CLIPBOARD_AUTO_CLEAR_SECONDS,
    val otpExpiryDurationMillis: Long = NotificationActionContract.DEFAULT_OTP_EXPIRY_MILLIS,
    val receivedAtEpochMs: Long? = null,
    val clipboardAutoClearExplicitlyConfigured: Boolean =
        clipboardAutoClearSeconds != NotificationActionContract.DEFAULT_CLIPBOARD_AUTO_CLEAR_SECONDS,
) {
    init {
        require(clipboardAutoClearSeconds >= 0) { "clipboardAutoClearSeconds must be non-negative" }
        require(otpExpiryDurationMillis >= 0L) { "otpExpiryDurationMillis must be non-negative" }
    }

    fun resolveClipboardAutoClearSeconds(configuredDelaySeconds: Int?): Int =
        if (clipboardAutoClearExplicitlyConfigured) {
            clipboardAutoClearSeconds.coerceAtLeast(0)
        } else {
            (configuredDelaySeconds ?: clipboardAutoClearSeconds).coerceAtLeast(0)
        }

    fun resolveExpiresAtEpochMs(nowEpochMs: Long): Long? {
        if (otpExpiryDurationMillis <= 0L) return null
        val base = receivedAtEpochMs ?: nowEpochMs
        return base + otpExpiryDurationMillis
    }
}
