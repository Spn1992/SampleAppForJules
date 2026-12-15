package com.mysmsapp.privatesms.core.telephony

/**
 * Candidate message metadata evaluated for inbox chronological ordering (`SPEC.md` Section 4.2)
 * and retention cleanup (`SPEC.md` Sections 4.4 and 4.9).
 */
data class TimestampedMessageRef<out T>(
    val id: T,
    val timestamp: EpochMillis,
    val isStarred: Boolean = false,
)

/**
 * Retention cutoff and chronological ordering rules operating on normalized [EpochMillis] values.
 *
 * Normalizing `Telephony.Mms.DATE` into [EpochMillis] prevents the ~56.87-year age miscalculation
 * where epoch-second MMS rows (`~1.79e9`) appear to date from January 1970 and would otherwise be
 * immediately purged by OTP or Promotions/Blocked cleanup jobs.
 */
object RetentionPolicy {
    /** Milliseconds in 24 hours, used by OTP (`1/3/7/30` days) and folder (`7/30/365` days) rules. */
    const val MILLIS_PER_DAY: Long = 24L * 60L * 60L * 1_000L

    /**
     * Chronological comparator for unified SMS + MMS inbox and conversation lists (newest first).
     */
    val INBOX_DESCENDING_COMPARATOR: Comparator<EpochMillis> =
        compareByDescending { it.value }

    /**
     * Computes the inclusive retention cutoff (`now - retentionWindowMillis`) when retention is
     * enabled (`retentionWindowMillis > 0L`), or returns `null` when auto-delete is turned off.
     */
    fun computeCutoff(
        now: EpochMillis,
        retentionWindowMillis: Long,
    ): EpochMillis? {
        if (retentionWindowMillis <= 0L) {
            return null
        }
        return now.minusMillis(retentionWindowMillis)
    }

    /**
     * Converts the retention cutoff to whole epoch seconds (`cutoff.value / 1000L`) for direct
     * SQL selection clauses against `content://mms` (`Telephony.Mms.DATE <= ?`).
     */
    fun computeMmsProviderCutoffSeconds(
        now: EpochMillis,
        retentionWindowMillis: Long,
    ): Long? = computeCutoff(now, retentionWindowMillis)?.toMmsProviderSeconds()

    /**
     * Evaluates whether a message is eligible for automatic retention cleanup:
     * - Starred messages are **never** auto-deleted (`SPEC.md` Sections 4.4 and 4.9).
     * - Disabled retention (`retentionWindowMillis <= 0L`) never deletes messages.
     * - Unpopulated/non-positive timestamps (`<= 0L`) are never auto-deleted to uphold the Golden
     *   Rule (`SPEC.md` Section 4: never silently lose a message due to malformed metadata).
     */
    fun isEligibleForCleanup(
        messageTimestamp: EpochMillis,
        now: EpochMillis,
        retentionWindowMillis: Long,
        isStarred: Boolean = false,
    ): Boolean {
        if (isStarred || !messageTimestamp.isPresent) {
            return false
        }
        val cutoff = computeCutoff(now, retentionWindowMillis) ?: return false
        return messageTimestamp <= cutoff
    }

    /**
     * Filters [candidates] down to those eligible for retention cleanup at [now].
     */
    fun <T> selectExpired(
        candidates: Iterable<TimestampedMessageRef<T>>,
        now: EpochMillis,
        retentionWindowMillis: Long,
    ): List<TimestampedMessageRef<T>> =
        candidates.filter { candidate ->
            isEligibleForCleanup(
                messageTimestamp = candidate.timestamp,
                now = now,
                retentionWindowMillis = retentionWindowMillis,
                isStarred = candidate.isStarred,
            )
        }

    /**
     * Sorts mixed SMS and MMS [TimestampedMessageRef] items newest-first using normalized [EpochMillis].
     */
    fun <T> sortInboxDescending(messages: Iterable<TimestampedMessageRef<T>>): List<TimestampedMessageRef<T>> =
        messages.sortedWith(compareByDescending<TimestampedMessageRef<T>> { it.timestamp.value })
}
