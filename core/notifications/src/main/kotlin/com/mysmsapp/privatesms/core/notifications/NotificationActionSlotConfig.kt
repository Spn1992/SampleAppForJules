package com.mysmsapp.privatesms.core.notifications

import java.util.Locale

/**
 * Selectable quick-action buttons for configurable non-OTP incoming SMS/MMS notification slots.
 */
enum class NotificationActionSlotOption(
    val storageValue: String,
) {
    REPLY(storageValue = "REPLY"),
    MARK_AS_READ(storageValue = "MARK_AS_READ"),
    MUTE(storageValue = "MUTE"),
    SNOOZE(storageValue = "SNOOZE"),
    ARCHIVE(storageValue = "ARCHIVE"),
    DELETE(storageValue = "DELETE"),
    BLOCK_SENDER(storageValue = "BLOCK_SENDER"),
    NONE(storageValue = "NONE"),
    ;

    companion object {
        fun fromStorageValueOrNull(raw: String?): NotificationActionSlotOption? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            return entries.firstOrNull {
                it.storageValue.equals(trimmed, ignoreCase = true) ||
                    it.name.equals(trimmed, ignoreCase = true)
            }
        }

        fun fromStorageValue(
            raw: String?,
            fallback: NotificationActionSlotOption,
        ): NotificationActionSlotOption = fromStorageValueOrNull(raw) ?: fallback
    }
}

/**
 * Timed mute duration presets applied when tapping the notification shade Mute action.
 * Reuses the standard 1h / 2h / 8h / 24h timed mute presets.
 */
enum class NotificationShadeMuteDuration(
    val hours: Int,
    val storageValue: String,
) {
    ONE_HOUR(hours = 1, storageValue = "1H"),
    TWO_HOURS(hours = 2, storageValue = "2H"),
    EIGHT_HOURS(hours = 8, storageValue = "8H"),
    TWENTY_FOUR_HOURS(hours = 24, storageValue = "24H"),
    ;

    val durationMillis: Long
        get() = hours * MILLIS_PER_HOUR

    companion object {
        private const val MILLIS_PER_HOUR: Long = 60L * 60L * 1000L
        val DEFAULT: NotificationShadeMuteDuration = ONE_HOUR
        val MIN_DURATION_MILLIS: Long = ONE_HOUR.durationMillis
        val MAX_DURATION_MILLIS: Long = TWENTY_FOUR_HOURS.durationMillis

        fun fromStorageValue(raw: String?): NotificationShadeMuteDuration {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return DEFAULT
            val upper = trimmed.uppercase(Locale.ROOT)
            entries
                .firstOrNull { it.storageValue == upper || it.name == upper }
                ?.let { return it }
            val numeric = trimmed.toLongOrNull() ?: return DEFAULT
            return entries.firstOrNull {
                it.hours.toLong() == numeric || it.durationMillis == numeric
            } ?: DEFAULT
        }

        fun fromDurationMillisOrNull(durationMillis: Long): NotificationShadeMuteDuration? =
            entries.firstOrNull { it.durationMillis == durationMillis }
    }
}

/**
 * Timed snooze duration presets applied when tapping the notification shade Snooze action.
 * Defaults to 1 hour ([NotificationActionContract.DEFAULT_REMINDER_SNOOZE_MILLIS]).
 */
enum class NotificationShadeSnoozeDuration(
    val minutes: Int,
    val storageValue: String,
) {
    FIFTEEN_MINUTES(minutes = 15, storageValue = "15M"),
    THIRTY_MINUTES(minutes = 30, storageValue = "30M"),
    ONE_HOUR(minutes = 60, storageValue = "1H"),
    THREE_HOURS(minutes = 180, storageValue = "3H"),
    EIGHT_HOURS(minutes = 480, storageValue = "8H"),
    ;

    val durationMillis: Long
        get() = minutes * MILLIS_PER_MINUTE

    companion object {
        private const val MILLIS_PER_MINUTE: Long = 60L * 1000L
        val DEFAULT: NotificationShadeSnoozeDuration = ONE_HOUR
        val MIN_DURATION_MILLIS: Long = FIFTEEN_MINUTES.durationMillis
        val MAX_DURATION_MILLIS: Long = EIGHT_HOURS.durationMillis

        fun fromStorageValue(raw: String?): NotificationShadeSnoozeDuration {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return DEFAULT
            val upper = trimmed.uppercase(Locale.ROOT)
            entries
                .firstOrNull { it.storageValue == upper || it.name == upper }
                ?.let { return it }
            val numeric = trimmed.toLongOrNull() ?: return DEFAULT
            return entries.firstOrNull {
                it.minutes.toLong() == numeric || it.durationMillis == numeric
            } ?: DEFAULT
        }

        fun fromDurationMillisOrNull(durationMillis: Long): NotificationShadeSnoozeDuration? =
            entries.firstOrNull { it.durationMillis == durationMillis }
    }
}

/**
 * Result of assigning a [NotificationActionSlotOption] to a notification action slot,
 * including swap metadata when the chosen action was already assigned to another slot.
 */
data class NotificationActionSlotAssignmentResult(
    val config: NotificationActionSlotsConfig,
    val swappedSlotIndex: Int? = null,
    val displacedAction: NotificationActionSlotOption? = null,
)

/**
 * Ordered three-slot action button configuration and default shade mute/snooze durations for
 * incoming non-OTP SMS/MMS notifications.
 */
data class NotificationActionSlotsConfig(
    val slot1: NotificationActionSlotOption = NotificationActionSlotOption.REPLY,
    val slot2: NotificationActionSlotOption = NotificationActionSlotOption.MARK_AS_READ,
    val slot3: NotificationActionSlotOption = NotificationActionSlotOption.DELETE,
    val defaultMuteDuration: NotificationShadeMuteDuration = NotificationShadeMuteDuration.DEFAULT,
    val defaultSnoozeDuration: NotificationShadeSnoozeDuration = NotificationShadeSnoozeDuration.DEFAULT,
) {
    val orderedSlots: List<NotificationActionSlotOption>
        get() = listOf(slot1, slot2, slot3)

    val hasMuteAction: Boolean
        get() = NotificationActionSlotOption.MUTE in orderedSlots

    val hasSnoozeAction: Boolean
        get() = NotificationActionSlotOption.SNOOZE in orderedSlots

    val isDefaultSlots: Boolean
        get() =
            slot1 == DEFAULT.slot1 &&
                slot2 == DEFAULT.slot2 &&
                slot3 == DEFAULT.slot3

    val isDefault: Boolean
        get() =
            isDefaultSlots &&
                defaultMuteDuration == DEFAULT.defaultMuteDuration &&
                defaultSnoozeDuration == DEFAULT.defaultSnoozeDuration

    /**
     * Ensures no duplicate active (non-[NotificationActionSlotOption.NONE]) actions appear across
     * the three slots by replacing later duplicates with [NotificationActionSlotOption.NONE].
     */
    fun normalize(): NotificationActionSlotsConfig {
        val seen = HashSet<NotificationActionSlotOption>(MAX_SLOTS)
        val normalized =
            orderedSlots.map { action ->
                if (action == NotificationActionSlotOption.NONE) {
                    NotificationActionSlotOption.NONE
                } else if (seen.add(action)) {
                    action
                } else {
                    NotificationActionSlotOption.NONE
                }
            }
        return copy(
            slot1 = normalized[SLOT_INDEX_1],
            slot2 = normalized[SLOT_INDEX_2],
            slot3 = normalized[SLOT_INDEX_3],
        )
    }

    /**
     * Assigns [action] to [slotIndex] (0, 1, or 2) and returns the updated configuration along
     * with swap metadata when [action] is active (non-NONE) and already occupies another slot.
     */
    fun assignSlot(
        slotIndex: Int,
        action: NotificationActionSlotOption,
    ): NotificationActionSlotAssignmentResult {
        val normalizedCurrent = normalize()
        if (slotIndex !in SLOT_INDEX_1..SLOT_INDEX_3) {
            return NotificationActionSlotAssignmentResult(config = normalizedCurrent)
        }
        val slots = normalizedCurrent.orderedSlots.toMutableList()
        val previous = slots[slotIndex]
        if (previous == action) {
            return NotificationActionSlotAssignmentResult(config = normalizedCurrent)
        }
        var swappedIndex: Int? = null
        var displaced: NotificationActionSlotOption? = null
        if (action != NotificationActionSlotOption.NONE) {
            val existingIndex = slots.indexOfFirst { it == action }
            if (existingIndex >= 0 && existingIndex != slotIndex) {
                slots[existingIndex] = previous
                swappedIndex = existingIndex
                displaced = previous
            }
        }
        slots[slotIndex] = action
        val updated =
            normalizedCurrent
                .copy(
                    slot1 = slots[SLOT_INDEX_1],
                    slot2 = slots[SLOT_INDEX_2],
                    slot3 = slots[SLOT_INDEX_3],
                ).normalize()
        return NotificationActionSlotAssignmentResult(
            config = updated,
            swappedSlotIndex = swappedIndex,
            displacedAction = displaced,
        )
    }

    companion object {
        const val MAX_SLOTS: Int = 3
        const val SLOT_INDEX_1: Int = 0
        const val SLOT_INDEX_2: Int = 1
        const val SLOT_INDEX_3: Int = 2

        val DEFAULT: NotificationActionSlotsConfig = NotificationActionSlotsConfig()

        fun fromRawSlots(
            slot1Raw: String?,
            slot2Raw: String?,
            slot3Raw: String?,
            muteDurationRaw: String?,
            snoozeDurationRaw: String? = null,
        ): NotificationActionSlotsConfig =
            NotificationActionSlotsConfig(
                slot1 = NotificationActionSlotOption.fromStorageValue(slot1Raw, DEFAULT.slot1),
                slot2 = NotificationActionSlotOption.fromStorageValue(slot2Raw, DEFAULT.slot2),
                slot3 = NotificationActionSlotOption.fromStorageValue(slot3Raw, DEFAULT.slot3),
                defaultMuteDuration = NotificationShadeMuteDuration.fromStorageValue(muteDurationRaw),
                defaultSnoozeDuration = NotificationShadeSnoozeDuration.fromStorageValue(snoozeDurationRaw),
            ).normalize()
    }
}
