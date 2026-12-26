package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import java.lang.ref.WeakReference

/**
 * Bounded physical SIM slot metadata used to register PII-free per-SIM notification channels.
 */
data class SimSlotChannelDescriptor(
    val slotNumber: Int,
    val carrierLabel: String? = null,
)

object NotificationChannelSupport {
    private const val MIN_PHONE_LIKE_DIGIT_COUNT = 7
    private val registrationLock = Any()

    @Volatile
    private var lastRegisteredKey: ChannelRegistrationKey? = null

    private class ChannelRegistrationKey(
        private val contextRef: WeakReference<Context>,
        private val localeLanguageTags: String,
    ) {
        fun matches(
            appContext: Context,
            languageTags: String,
        ): Boolean = contextRef.get() === appContext && localeLanguageTags == languageTags
    }

    fun ensureChannelsRegistered(context: Context) {
        val appContext = context.applicationContext ?: context
        val localeLanguageTags =
            context.resources.configuration.locales
                .toLanguageTags()
        if (lastRegisteredKey?.matches(appContext, localeLanguageTags) == true) {
            return
        }
        synchronized(registrationLock) {
            if (lastRegisteredKey?.matches(appContext, localeLanguageTags) == true) {
                return
            }
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val channels = NotificationChannelsContract.allChannels.map { spec -> buildStaticChannel(context, spec) }
            manager.createNotificationChannels(channels)
            lastRegisteredKey = ChannelRegistrationKey(WeakReference(appContext), localeLanguageTags)
        }
    }

    @VisibleForTesting
    internal fun resetRegistrationCacheForTesting() {
        synchronized(registrationLock) {
            lastRegisteredKey = null
        }
    }

    private fun buildStaticChannel(
        context: Context,
        spec: NotificationChannelSpec,
    ): NotificationChannel {
        val importance =
            if (spec.silentByDefault) {
                NotificationManager.IMPORTANCE_LOW
            } else {
                NotificationManager.IMPORTANCE_HIGH
            }
        val channelName = spec.displayNameResId?.let(context::getString) ?: spec.displayName
        return NotificationChannel(
            spec.channelId,
            channelName,
            importance,
        ).apply {
            spec.descriptionResId?.let(context::getString)?.let { channelDescription ->
                description = channelDescription
            }
            if (spec.silentByDefault) {
                setSound(null, null)
                enableVibration(false)
            }
            lockscreenVisibility =
                when {
                    spec.hideCompletelyOnLockScreen -> Notification.VISIBILITY_SECRET
                    spec.redactSensitiveLockScreenPreview -> Notification.VISIBILITY_PRIVATE
                    else -> Notification.VISIBILITY_PUBLIC
                }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                setAllowBubbles(spec.allowBubbles)
            }
        }
    }

    /**
     * Registers bounded physical-slot notification channels (`messages_sim_slot_1`,
     * `messages_sim_slot_2`, ...) with `IMPORTANCE_HIGH` and `Notification.VISIBILITY_PRIVATE`.
     *
     * On API 26+, calling `createNotificationChannels` for an existing slot channel updates only
     * its display name and description when carrier labels change while preserving user-chosen
     * notification sounds, vibration patterns, and Do Not Disturb overrides.
     */
    fun ensureSimSlotChannelsRegistered(
        context: Context,
        slots: List<SimSlotChannelDescriptor>,
    ): List<String> {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return emptyList()
        val registeredIds = ArrayList<String>(slots.size)
        val normalizedSlots =
            slots
                .filter { it.slotNumber in 1..NotificationChannelRouter.MAX_PER_SIM_SLOTS }
                .sortedBy { it.slotNumber }
                .distinctBy { it.slotNumber }
        val channels = ArrayList<NotificationChannel>(normalizedSlots.size)
        for (slot in normalizedSlots) {
            val channelId = NotificationChannelRouter.simSlotChannelId(slot.slotNumber) ?: continue
            val channelName =
                buildSimSlotChannelDisplayName(
                    context = context,
                    slotNumber = slot.slotNumber,
                    carrierLabel = slot.carrierLabel,
                )
            val channel =
                NotificationChannel(
                    channelId,
                    channelName,
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description =
                        context.getString(
                            R.string.notification_channel_sim_slot_description,
                            slot.slotNumber,
                        )
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        setAllowBubbles(true)
                    }
                }
            channels += channel
            registeredIds += channelId
        }
        if (channels.isNotEmpty()) {
            manager.createNotificationChannels(channels)
        }
        return registeredIds
    }

    fun buildSimSlotChannelDisplayName(
        context: Context,
        slotNumber: Int,
        carrierLabel: String?,
    ): String {
        val sanitizedCarrier = sanitizeCarrierLabel(carrierLabel, slotNumber)
        return if (sanitizedCarrier != null) {
            context.getString(
                R.string.notification_channel_sim_slot_name_with_carrier,
                slotNumber,
                sanitizedCarrier,
            )
        } else {
            context.getString(R.string.notification_channel_sim_slot_name, slotNumber)
        }
    }

    private fun sanitizeCarrierLabel(
        rawLabel: String?,
        slotNumber: Int,
    ): String? {
        val trimmed = rawLabel?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (trimmed.equals("SIM $slotNumber", ignoreCase = true)) return null
        val digitCount = trimmed.count { it.isDigit() }
        if (digitCount >= MIN_PHONE_LIKE_DIGIT_COUNT) return null
        return trimmed
    }

    fun canPostNotifications(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    fun requestCodeForAction(
        notificationId: Int,
        salt: Int,
    ): Int = ((notificationId * 31) + salt) and 0x7FFFFFFF
}
