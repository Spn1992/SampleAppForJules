package com.mysmsapp.privatesms.core.model

/**
 * Configurable retention window for OTP messages (`SPEC.md` Section 4.4).
 * Defaults to [OFF] so messages are never auto-deleted without explicit user opt-in.
 */
enum class OtpRetentionWindow(
    val days: Int?,
) {
    OFF(null),
    DAYS_1(1),
    DAYS_3(3),
    DAYS_7(7),
    DAYS_30(30),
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
) {
    OFF(null),
    DAYS_7(7),
    DAYS_30(30),
    DAYS_365(365),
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
 * Configurable retention window for the Recycle Bin (`TRASH_OWNED`).
 * Defaults to [DAYS_30] so deleted messages remain recoverable for 30 days unless changed.
 */
enum class RecycleBinRetentionWindow(
    val days: Int,
) {
    DAYS_7(7),
    DAYS_14(14),
    DAYS_30(30),
    DAYS_60(60),
    DAYS_90(90),
    ;

    val retentionMillis: Long
        get() = days * MILLIS_PER_DAY

    companion object {
        private const val MILLIS_PER_DAY = 24L * 60L * 60L * 1_000L

        fun fromStorageValue(raw: String?): RecycleBinRetentionWindow {
            if (raw.isNullOrBlank()) return DAYS_30
            val trimmed = raw.trim()
            entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }?.let { return it }
            val parsedDays = trimmed.toIntOrNull() ?: return DAYS_30
            return entries.firstOrNull { it.days == parsedDays } ?: DAYS_30
        }
    }
}

/**
 * Persisted auto-delete retention windows across all four eligible inbox buckets
 * and the configurable Recycle Bin retention duration.
 * All inbox auto-delete buckets default to OFF and spare starred, `VAULT_OWNED`, and (by default)
 * unread messages. Recycle Bin retention defaults to [RecycleBinRetentionWindow.DAYS_30].
 */
data class RetentionPreferences(
    val otp: OtpRetentionWindow = OtpRetentionWindow.OFF,
    val promotions: FolderRetentionWindow = FolderRetentionWindow.OFF,
    val blocked: FolderRetentionWindow = FolderRetentionWindow.OFF,
    val spam: FolderRetentionWindow = FolderRetentionWindow.OFF,
    val keepUnread: Boolean = true,
    val recycleBin: RecycleBinRetentionWindow = RecycleBinRetentionWindow.DAYS_30,
) {
    val hasAnyEnabled: Boolean
        get() =
            otp != OtpRetentionWindow.OFF ||
                promotions != FolderRetentionWindow.OFF ||
                blocked != FolderRetentionWindow.OFF ||
                spam != FolderRetentionWindow.OFF
}

/**
 * Configurable opt-in per-conversation auto-delete timer window.
 * Defaults to [OFF] so messages in a conversation are never auto-deleted without explicit user opt-in.
 */
enum class ThreadAutoDeleteWindow(
    val days: Int?,
) {
    OFF(null),
    DAYS_1(1),
    DAYS_7(7),
    DAYS_30(30),
    DAYS_90(90),
    ;

    val retentionMillis: Long
        get() = (days ?: 0) * MILLIS_PER_DAY

    val isEnabled: Boolean
        get() = days != null

    companion object {
        private const val MILLIS_PER_DAY = 24L * 60L * 60L * 1_000L

        fun fromStorageValue(raw: String?): ThreadAutoDeleteWindow {
            if (raw.isNullOrBlank()) return OFF
            val trimmed = raw.trim()
            entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }?.let { return it }
            val parsedDays = trimmed.toIntOrNull() ?: return OFF
            return entries.firstOrNull { it.days == parsedDays } ?: OFF
        }

        fun fromDays(days: Int?): ThreadAutoDeleteWindow = if (days == null) OFF else entries.firstOrNull { it.days == days } ?: OFF
    }
}
