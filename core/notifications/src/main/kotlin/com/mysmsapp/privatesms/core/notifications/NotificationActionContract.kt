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

    const val ACTION_RECEIVER_CLASS_NAME =
        "com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionReceiver"

    const val ACTION_REPLY = "com.mysmsapp.privatesms.action.NOTIFICATION_REPLY"
    const val ACTION_MARK_AS_READ = "com.mysmsapp.privatesms.action.NOTIFICATION_MARK_AS_READ"
    const val ACTION_COPY_OTP = "com.mysmsapp.privatesms.action.NOTIFICATION_COPY_OTP"
    const val ACTION_COPY_AND_DELETE_OTP = "com.mysmsapp.privatesms.action.NOTIFICATION_COPY_AND_DELETE_OTP"
    const val ACTION_BLOCK_SENDER = "com.mysmsapp.privatesms.action.NOTIFICATION_BLOCK_SENDER"
    const val ACTION_SNOOZE_REMINDER = "com.mysmsapp.privatesms.action.NOTIFICATION_SNOOZE_REMINDER"
    const val ACTION_MARK_REMINDER_DONE = "com.mysmsapp.privatesms.action.NOTIFICATION_MARK_REMINDER_DONE"
    const val ACTION_RETRY_SCHEDULED_SMS = "com.mysmsapp.privatesms.action.NOTIFICATION_RETRY_SCHEDULED_SMS"

    const val KEY_TEXT_REPLY = "com.mysmsapp.privatesms.extra.KEY_TEXT_REPLY"

    const val EXTRA_SENDER = "com.mysmsapp.privatesms.extra.NOTIFICATION_SENDER"
    const val EXTRA_THREAD_ID = "com.mysmsapp.privatesms.extra.NOTIFICATION_THREAD_ID"
    const val EXTRA_SUB_ID = "com.mysmsapp.privatesms.extra.NOTIFICATION_SUB_ID"
    const val EXTRA_NOTIFICATION_ID = "com.mysmsapp.privatesms.extra.NOTIFICATION_ID"
    const val EXTRA_OTP_CODE = "com.mysmsapp.privatesms.extra.NOTIFICATION_OTP_CODE"
    const val EXTRA_MESSAGE_URI = "com.mysmsapp.privatesms.extra.NOTIFICATION_MESSAGE_URI"
    const val EXTRA_SCHEDULE_UUID = "com.mysmsapp.privatesms.extra.NOTIFICATION_SCHEDULE_UUID"
    const val EXTRA_REMINDER_ID = "com.mysmsapp.privatesms.extra.NOTIFICATION_REMINDER_ID"

    const val EXTRA_OPEN_CONVERSATION = "com.mysmsapp.privatesms.extra.OPEN_CONVERSATION"
    const val EXTRA_CONVERSATION_SENDER = "com.mysmsapp.privatesms.extra.CONVERSATION_SENDER"
    const val EXTRA_CONVERSATION_THREAD_ID = "com.mysmsapp.privatesms.extra.CONVERSATION_THREAD_ID"
    const val EXTRA_NOTIFICATION_DESTINATION = "com.mysmsapp.privatesms.extra.NOTIFICATION_DESTINATION"

    const val DESTINATION_REMINDERS = "reminders"
    const val DESTINATION_SCHEDULER = "scheduler"
}
