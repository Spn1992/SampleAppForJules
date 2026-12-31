package com.mysmsapp.privatesms.core.notifications

import android.content.Context
import androidx.annotation.StringRes

@StringRes
internal fun NotificationShadeSnoozeDuration.shortLabelRes(): Int =
    when (this) {
        NotificationShadeSnoozeDuration.FIFTEEN_MINUTES -> R.string.notification_snooze_short_15m
        NotificationShadeSnoozeDuration.THIRTY_MINUTES -> R.string.notification_snooze_short_30m
        NotificationShadeSnoozeDuration.ONE_HOUR -> R.string.notification_snooze_short_1h
        NotificationShadeSnoozeDuration.THREE_HOURS -> R.string.notification_snooze_short_3h
        NotificationShadeSnoozeDuration.EIGHT_HOURS -> R.string.notification_snooze_short_8h
    }

@StringRes
internal fun NotificationShadeMuteDuration.shortLabelRes(): Int =
    when (this) {
        NotificationShadeMuteDuration.ONE_HOUR -> R.string.notification_mute_short_1h
        NotificationShadeMuteDuration.TWO_HOURS -> R.string.notification_mute_short_2h
        NotificationShadeMuteDuration.EIGHT_HOURS -> R.string.notification_mute_short_8h
        NotificationShadeMuteDuration.TWENTY_FOUR_HOURS -> R.string.notification_mute_short_24h
    }

internal fun formatSnoozeActionLabel(
    context: Context,
    snoozeDurationMillis: Long,
): String {
    val preset = NotificationShadeSnoozeDuration.fromDurationMillisOrNull(snoozeDurationMillis)
    return if (preset != null) {
        context.getString(
            R.string.notification_action_snooze_duration_format,
            context.getString(preset.shortLabelRes()),
        )
    } else {
        context.getString(R.string.notification_action_snooze)
    }
}

internal fun formatMuteActionLabel(
    context: Context,
    muteDurationMillis: Long,
): String {
    val preset = NotificationShadeMuteDuration.fromDurationMillisOrNull(muteDurationMillis)
    return if (preset != null) {
        context.getString(
            R.string.notification_action_mute_duration_format,
            context.getString(preset.shortLabelRes()),
        )
    } else {
        context.getString(R.string.notification_action_mute)
    }
}
