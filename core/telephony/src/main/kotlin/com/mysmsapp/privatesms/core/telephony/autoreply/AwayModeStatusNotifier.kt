package com.mysmsapp.privatesms.core.telephony.autoreply

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.mysmsapp.privatesms.core.common.AppLaunchIntentContract
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.NotificationPrivacyLockSupport
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.R
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionReceiver
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages the ongoing local status notification while Away Mode is active, including a one-tap
 * Turn Off action so users do not leave auto-reply enabled accidentally.
 */
interface AwayModeStatusNotifier {
    fun showOrUpdate(
        settings: AwayModeSettings,
        nowEpochMillis: Long = System.currentTimeMillis(),
    )

    fun cancel()

    companion object {
        const val CHANNEL_AWAY_MODE_STATUS = "away_mode_status"
        const val AWAY_MODE_STATUS_NOTIFICATION_ID = 109
        const val ACTION_TURN_OFF_AWAY_MODE = "com.mysmsapp.privatesms.action.NOTIFICATION_TURN_OFF_AWAY_MODE"
        private const val REQUEST_CODE_TURN_OFF = 10901
        private const val REQUEST_CODE_OPEN_APP = 10902

        fun buildTurnOffIntent(context: Context): Intent =
            Intent(context, NotificationActionReceiver::class.java).apply {
                action = ACTION_TURN_OFF_AWAY_MODE
                putExtra(
                    NotificationActionContract.EXTRA_NOTIFICATION_ID,
                    AWAY_MODE_STATUS_NOTIFICATION_ID,
                )
            }
    }
}

object NoOpAwayModeStatusNotifier : AwayModeStatusNotifier {
    override fun showOrUpdate(
        settings: AwayModeSettings,
        nowEpochMillis: Long,
    ) = Unit

    override fun cancel() = Unit
}

private val AWAY_MODE_SHORT_TIME_FORMATTERS = ConcurrentHashMap<Locale, DateTimeFormatter>()

private fun formatAwayModeExpiryTime(expiresAtEpochMillis: Long): String {
    val locale = Locale.getDefault()
    val formatter =
        AWAY_MODE_SHORT_TIME_FORMATTERS.computeIfAbsent(locale) { targetLocale ->
            DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(targetLocale)
        }
    return Instant
        .ofEpochMilli(expiresAtEpochMillis)
        .atZone(ZoneId.systemDefault())
        .format(formatter)
}

@Singleton
class AndroidAwayModeStatusNotifier private constructor(
    private val context: Context,
    private val vaultAuthSessionManagerProvider: (() -> VaultAuthSessionManager?)?,
) : AwayModeStatusNotifier {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        vaultAuthSessionManager: Lazy<VaultAuthSessionManager>,
    ) : this(
        context = context,
        vaultAuthSessionManagerProvider = { vaultAuthSessionManager.get() },
    )

    constructor(
        context: Context,
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
    ) : this(
        context = context,
        vaultAuthSessionManagerProvider = vaultAuthSessionManager?.let { manager -> { manager } },
    )

    private val isWholeAppLocked: Boolean
        get() = NotificationPrivacyLockSupport.isWholeAppLocked(vaultAuthSessionManagerProvider)

    @SuppressLint("MissingPermission")
    override fun showOrUpdate(
        settings: AwayModeSettings,
        nowEpochMillis: Long,
    ) {
        val activation = settings.resolveActiveActivation(nowEpochMillis, ZoneId.systemDefault())
        if (activation == null) {
            cancel()
            return
        }
        if (!canPostNotifications()) return
        ensureStatusChannel()

        val presetLabel = presetLabel(activation.preset)
        val title = context.getString(R.string.away_mode_notification_title, presetLabel)
        val contentText = buildContentText(activation, nowEpochMillis)

        val isLocked = isWholeAppLocked
        val builder =
            NotificationCompat
                .Builder(context, AwayModeStatusNotifier.CHANNEL_AWAY_MODE_STATUS)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(title)
                .setContentText(contentText)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setVisibility(
                    if (isLocked) {
                        NotificationCompat.VISIBILITY_PRIVATE
                    } else {
                        NotificationCompat.VISIBILITY_PUBLIC
                    },
                )

        if (!isLocked) {
            builder.addAction(
                0,
                context.getString(R.string.away_mode_notification_action_turn_off),
                buildTurnOffPendingIntent(),
            )
        }

        buildContentPendingIntent()?.let { builder.setContentIntent(it) }

        runCatching {
            NotificationManagerCompat
                .from(context)
                .notify(AwayModeStatusNotifier.AWAY_MODE_STATUS_NOTIFICATION_ID, builder.build())
        }
    }

    private fun buildContentText(
        activation: AwayModeActivation,
        nowEpochMillis: Long,
    ): String =
        when (activation) {
            is AwayModeActivation.Manual -> {
                val expiresAt = activation.expiresAtEpochMillis
                if (expiresAt != null && expiresAt > nowEpochMillis) {
                    val formattedTime = formatAwayModeExpiryTime(expiresAt)
                    context.getString(R.string.away_mode_notification_body_until, formattedTime)
                } else {
                    context.getString(R.string.away_mode_notification_body_manual)
                }
            }
            is AwayModeActivation.Scheduled -> {
                val formattedTime = formatAwayModeExpiryTime(activation.windowEndsAtEpochMillis)
                val scheduleLabel = activation.rule.label.trim()
                if (scheduleLabel.isNotEmpty()) {
                    context.getString(
                        R.string.away_mode_notification_body_scheduled_labeled,
                        scheduleLabel,
                        formattedTime,
                    )
                } else {
                    context.getString(R.string.away_mode_notification_body_scheduled, formattedTime)
                }
            }
        }

    private fun buildTurnOffPendingIntent(): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_TURN_OFF,
            AwayModeStatusNotifier.buildTurnOffIntent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun buildContentPendingIntent(): PendingIntent? =
        PendingIntent.getActivity(
            context,
            REQUEST_CODE_OPEN_APP,
            AppLaunchIntentContract.buildMainActivityIntent(
                context = context,
                flags = AppLaunchIntentContract.STANDARD_LAUNCH_ACTIVITY_FLAGS,
            ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    override fun cancel() {
        runCatching {
            NotificationManagerCompat
                .from(context)
                .cancel(AwayModeStatusNotifier.AWAY_MODE_STATUS_NOTIFICATION_ID)
        }
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted =
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return runCatching {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }.getOrDefault(false)
    }

    private fun ensureStatusChannel() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(AwayModeStatusNotifier.CHANNEL_AWAY_MODE_STATUS) != null) {
            return
        }
        val channel =
            NotificationChannel(
                AwayModeStatusNotifier.CHANNEL_AWAY_MODE_STATUS,
                context.getString(R.string.away_mode_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.away_mode_notification_channel_description)
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
        runCatching { manager.createNotificationChannel(channel) }
    }

    private fun presetLabel(preset: AwayModePreset): String =
        when (preset) {
            AwayModePreset.DRIVING -> context.getString(R.string.away_mode_preset_driving)
            AwayModePreset.MEETING -> context.getString(R.string.away_mode_preset_meeting)
            AwayModePreset.VACATION -> context.getString(R.string.away_mode_preset_vacation)
        }

    companion object {
        private const val REQUEST_CODE_TURN_OFF = 10901
        private const val REQUEST_CODE_OPEN_APP = 10902
    }
}
