package com.mysmsapp.privatesms.core.common

/**
 * Shared encrypted `AppMetadataDao` key matching `SettingsExperiencePreferencesStore.KEY_SMS_SEND_DELAY_SECONDS`.
 */
const val KEY_SMS_SEND_DELAY_SECONDS: String = "sms_send_delay_seconds"

/**
 * Shared encrypted `AppMetadataDao` key matching `SettingsExperiencePreferencesStore.KEY_ENTER_KEY_SENDS_MESSAGE`.
 */
const val KEY_ENTER_KEY_SENDS_MESSAGE: String = "enter_key_sends_message"

/**
 * Shared encrypted `AppMetadataDao` key matching `SettingsExperiencePreferencesStore.KEY_CONVERSATION_DOUBLE_TAP_ACTION`.
 */
const val KEY_CONVERSATION_DOUBLE_TAP_ACTION: String = "conversation_double_tap_action"

/**
 * Shared encrypted `AppMetadataDao` key matching `InboxPreferencesStore.KEY_KEEP_ARCHIVED_CHATS_ARCHIVED`.
 */
const val KEY_KEEP_ARCHIVED_CHATS_ARCHIVED: String = "pref_keep_archived_chats_archived"

/**
 * Parses persisted `enter_key_sends_message` values into a boolean flag (defaulting to `false`).
 */
fun parseEnterKeySendsMessage(raw: String?): Boolean =
    raw
        ?.trim()
        ?.equals("true", ignoreCase = true) == true

/**
 * Parses persisted `pref_keep_archived_chats_archived` values strictly into a boolean flag
 * (defaulting to `false` when missing or malformed).
 */
fun parseKeepArchivedChatsArchived(raw: String?): Boolean =
    raw
        ?.trim()
        ?.equals("true", ignoreCase = true) == true

const val DEFAULT_SMS_SEND_DELAY_TICK_MS: Long = 1_000L
const val SEND_DELAY_THREE_SECONDS: Int = 3
const val SEND_DELAY_FIVE_SECONDS: Int = 5
const val SEND_DELAY_THIRTY_SECONDS: Int = 30
const val SEND_DELAY_EXTEND_SECONDS: Int = 10
const val SEND_DELAY_MILESTONE_SECONDS: Int = 5

/**
 * Upper bound for an active send-delay countdown (5 minutes), allowing at least 10 repeated
 * `+10s` extensions even when starting from the 30-second preset (WCAG 2.2 SC 2.2.1).
 */
const val MAX_SMS_SEND_DELAY_SECONDS: Int = 300

/**
 * Shared immutable countdown state for an adjustable delayed SMS send window.
 */
data class SendDelayCountdownState(
    val remainingSeconds: Int,
    val totalSeconds: Int = remainingSeconds,
    val isPaused: Boolean = false,
    val extensionCount: Int = 0,
) {
    fun tick(): SendDelayCountdownState =
        if (isPaused) {
            this
        } else {
            copy(remainingSeconds = (remainingSeconds - 1).coerceAtLeast(0))
        }

    fun togglePause(): SendDelayCountdownState = copy(isPaused = !isPaused)

    fun extend(extraSeconds: Int = SEND_DELAY_EXTEND_SECONDS): SendDelayCountdownState {
        if (extraSeconds <= 0) return this
        val nextRemaining = extendSmsSendDelaySeconds(remainingSeconds, extraSeconds)
        return copy(
            remainingSeconds = nextRemaining,
            totalSeconds = maxOf(totalSeconds, nextRemaining),
            extensionCount = extensionCount + 1,
        )
    }
}

private fun normalizeNumericSendDelaySeconds(seconds: Int): Int =
    when {
        seconds >= SEND_DELAY_THIRTY_SECONDS -> SEND_DELAY_THIRTY_SECONDS
        seconds >= SEND_DELAY_FIVE_SECONDS -> SEND_DELAY_FIVE_SECONDS
        seconds >= SEND_DELAY_THREE_SECONDS -> SEND_DELAY_THREE_SECONDS
        else -> 0
    }

/**
 * Parses persisted `sms_send_delay_seconds` values stored by Settings (`0` / `3` / `5` / `30` or
 * `OFF` / `THREE_SECONDS` / `FIVE_SECONDS` / `THIRTY_SECONDS`) into normalized countdown seconds.
 */
fun parseSmsSendDelaySeconds(raw: String?): Int {
    val normalized = raw?.trim().orEmpty().uppercase()
    return when (normalized) {
        "", "0", "OFF" -> 0
        "3", "THREE_SECONDS" -> SEND_DELAY_THREE_SECONDS
        "5", "FIVE_SECONDS" -> SEND_DELAY_FIVE_SECONDS
        "30", "THIRTY_SECONDS" -> SEND_DELAY_THIRTY_SECONDS
        else -> normalized.toIntOrNull()?.let(::normalizeNumericSendDelaySeconds) ?: 0
    }
}

/**
 * Scales a non-zero send-delay window upward when Android's `AccessibilityManager` recommends a
 * longer interactive timeout (WCAG 2.2 SC 2.2.1), capped at [MAX_SMS_SEND_DELAY_SECONDS].
 */
fun resolveAccessibleSmsSendDelaySeconds(
    baseDelaySeconds: Int,
    recommendedTimeoutMillis: Long?,
): Int {
    if (baseDelaySeconds <= 0) return 0
    val baseMillis = baseDelaySeconds.toLong() * DEFAULT_SMS_SEND_DELAY_TICK_MS
    val recommended = recommendedTimeoutMillis ?: return baseDelaySeconds
    if (recommended <= baseMillis) return baseDelaySeconds
    val recommendedSeconds =
        if (recommended >= MAX_SMS_SEND_DELAY_SECONDS.toLong() * DEFAULT_SMS_SEND_DELAY_TICK_MS) {
            MAX_SMS_SEND_DELAY_SECONDS
        } else {
            ((recommended + DEFAULT_SMS_SEND_DELAY_TICK_MS - 1L) / DEFAULT_SMS_SEND_DELAY_TICK_MS).toInt()
        }
    return maxOf(baseDelaySeconds, recommendedSeconds).coerceAtMost(MAX_SMS_SEND_DELAY_SECONDS)
}

/**
 * Extends an active send-delay countdown by [extraSeconds], capped at [MAX_SMS_SEND_DELAY_SECONDS].
 */
fun extendSmsSendDelaySeconds(
    currentRemainingSeconds: Int,
    extraSeconds: Int = SEND_DELAY_EXTEND_SECONDS,
): Int {
    if (extraSeconds <= 0) return currentRemainingSeconds.coerceAtLeast(0)
    val safeCurrent = currentRemainingSeconds.coerceAtLeast(0).toLong()
    val next = safeCurrent + extraSeconds.toLong()
    return next.coerceAtMost(MAX_SMS_SEND_DELAY_SECONDS.toLong()).toInt()
}

/**
 * Returns `true` only on key countdown transitions (initial start, pause/resume toggle, extension,
 * or reaching the 5-second warning milestone from a longer window) so TalkBack is not spammed
 * every second during the countdown (WCAG 2.2 SC 4.1.3).
 */
fun shouldAnnounceSendDelayCountdown(
    previousRemainingSeconds: Int?,
    currentRemainingSeconds: Int,
    wasPaused: Boolean,
    isPaused: Boolean,
): Boolean =
    when {
        previousRemainingSeconds == null -> true
        wasPaused != isPaused -> true
        currentRemainingSeconds > previousRemainingSeconds -> true
        !isPaused &&
            previousRemainingSeconds > SEND_DELAY_MILESTONE_SECONDS &&
            currentRemainingSeconds == SEND_DELAY_MILESTONE_SECONDS -> true
        else -> false
    }
