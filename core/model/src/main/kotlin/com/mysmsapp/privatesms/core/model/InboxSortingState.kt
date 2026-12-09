package com.mysmsapp.privatesms.core.model

/**
 * Tracks offline background inbox classification progress, strictly gated behind both
 * onboarding completion and active `RoleManager.ROLE_SMS` ownership.
 */
sealed interface InboxSortingState {
    /**
     * Initial state while onboarding is still in progress. Zero Telephony provider queries occur.
     */
    data object BlockedUntilOnboardingComplete : InboxSortingState

    /**
     * Entered immediately if `RoleManager.ROLE_SMS` is revoked after onboarding completed.
     */
    data object PausedDefaultSmsRoleLost : InboxSortingState

    /**
     * Actively classifying existing SMS messages on-device.
     */
    data class SortingInBackground(
        val processedMessages: Int,
        val totalMessages: Int,
        val rulePackVersion: String = "2.4",
    ) : InboxSortingState {
        val progressPercent: Int
            get() = if (totalMessages > 0) {
                ((processedMessages.toLong() * 100L) / totalMessages.toLong()).toInt().coerceIn(0, 100)
            } else {
                0
            }
    }

    /**
     * Initial history sync and local deterministic sorting finished.
     */
    data class UpToDate(
        val categorizedMessages: Int,
        val rulePackVersion: String = "2.4",
    ) : InboxSortingState
}
