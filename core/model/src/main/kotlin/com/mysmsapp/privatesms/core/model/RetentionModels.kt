package com.mysmsapp.privatesms.core.model

/**
 * Configurable retention window for OTP messages (`SPEC.md` Section 4.4).
 * Defaults to [OFF] so messages are never auto-deleted without explicit user opt-in.
 */
enum class OtpRetentionWindow(
    val days: Int?,
    @Deprecated(
        message = "Use labelRes() or localizedLabel() from :core:designsystem for localized UI text.",
    )
    val label: String,
) {
    OFF(null, "Off"),
    DAYS_1(1, "1 day"),
    DAYS_3(3, "3 days"),
    DAYS_7(7, "7 days"),
    DAYS_30(30, "30 days"),
    ;

    val retentionMillis: Long
        get() = (days ?: 0) * MILLIS_PER_DAY

    companion object {
        private const val MILLIS_PER_DAY = 24L * 60L * 60L * 1_000L

        fun fromStorageValue(raw: String?): OtpRetentionWindow {
            if (raw.isNullOrBlank()) return OFF
            val trimmed = raw.trim()
            entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }?.let { return it }
            val parsedDays = trimmed.toIntOrNull() ?: return OFF
            return entries.firstOrNull { it.days == parsedDays } ?: OFF
        }
    }
}

/**
 * Configurable retention window for Promotions, Blocked, and Spam buckets (`SPEC.md` Sections 4.4 & 4.9).
 * Defaults to [OFF] so messages are never auto-deleted without explicit user opt-in.
 */
enum class FolderRetentionWindow(
    val days: Int?,
    @Deprecated(
        message = "Use labelRes() or localizedLabel() from :core:designsystem for localized UI text.",
    )
    val label: String,
) {
    OFF(null, "Off"),
    DAYS_7(7, "7 days"),
    DAYS_30(30, "30 days"),
    DAYS_365(365, "1 year"),
    ;

    val retentionMillis: Long
        get() = (days ?: 0) * MILLIS_PER_DAY

    companion object {
        private const val MILLIS_PER_DAY = 24L * 60L * 60L * 1_000L

        fun fromStorageValue(raw: String?): FolderRetentionWindow {
            if (raw.isNullOrBlank()) return OFF
            val trimmed = raw.trim()
            entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }?.let { return it }
            val parsedDays = trimmed.toIntOrNull() ?: return OFF
            return entries.firstOrNull { it.days == parsedDays } ?: OFF
        }
    }
}

/**
 * Persisted auto-delete retention windows across all four eligible inbox buckets.
 * All buckets default to OFF and spare starred, `VAULT_OWNED`, and (by default) unread messages.
 */
data class RetentionPreferences(
    val otp: OtpRetentionWindow = OtpRetentionWindow.OFF,
    val promotions: FolderRetentionWindow = FolderRetentionWindow.OFF,
    val blocked: FolderRetentionWindow = FolderRetentionWindow.OFF,
    val spam: FolderRetentionWindow = FolderRetentionWindow.OFF,
    val keepUnread: Boolean = true,
) {
    val hasAnyEnabled: Boolean
        get() =
            otp != OtpRetentionWindow.OFF ||
                promotions != FolderRetentionWindow.OFF ||
                blocked != FolderRetentionWindow.OFF ||
                spam != FolderRetentionWindow.OFF
}
