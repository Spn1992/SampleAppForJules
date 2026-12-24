package com.mysmsapp.privatesms.feature.backup.ui

import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Shared thread-safe [DateTimeFormatter] caches for backup archive and run-history timestamps.
 */
internal object BackupTimestampFormatters {
    private const val ARCHIVE_TIMESTAMP_PATTERN = "MMM d, hh:mm a"
    private const val BACKUP_HISTORY_TIMESTAMP_PATTERN = "MMM d, HH:mm"

    private val archiveTimestampFormatters = ConcurrentHashMap<Locale, DateTimeFormatter>()
    private val backupHistoryTimestampFormatters = ConcurrentHashMap<Locale, DateTimeFormatter>()

    internal fun archiveTimestampFormatter(locale: Locale): DateTimeFormatter =
        archiveTimestampFormatters.computeIfAbsent(locale) {
            DateTimeFormatter.ofPattern(ARCHIVE_TIMESTAMP_PATTERN, it)
        }

    internal fun backupHistoryTimestampFormatter(locale: Locale): DateTimeFormatter =
        backupHistoryTimestampFormatters.computeIfAbsent(locale) {
            DateTimeFormatter.ofPattern(BACKUP_HISTORY_TIMESTAMP_PATTERN, it)
        }
}
