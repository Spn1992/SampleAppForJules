package com.mysmsapp.privatesms.core.telephony

/**
 * Strongly-typed Unix epoch timestamp in **milliseconds**.
 *
 * Android's [android.provider.Telephony.Sms] provider persists `DATE` and `DATE_SENT` in
 * milliseconds (`SmsProvider.java:L783`), whereas [android.provider.Telephony.Mms] persists
 * `DATE` and `DATE_SENT` in whole epoch **seconds** (`MmsProvider.java:L476-L480`).
 *
 * All in-app domain logic, Room entities (`MessageMeta`), inbox sorting (`SPEC.md` Section 4.2),
 * and retention policies (`SPEC.md` Sections 4.4 and 4.9) consume normalized [EpochMillis] values
 * matching `normalized_date` in AOSP `MmsSmsProvider.java:L1004-L1007`.
 */
@JvmInline
value class EpochMillis(
    val value: Long,
) : Comparable<EpochMillis> {
    /**
     * True when this timestamp represents a populated positive instant (`> 0L`).
     * `0L` is preserved as the sentinel for absent optional columns such as `Mms.DATE_SENT`.
     */
    val isPresent: Boolean
        get() = value > 0L

    /**
     * Whole epoch seconds (`value / 1000L`), matching AOSP `MmsProvider` storage units.
     */
    val epochSeconds: Long
        get() = value / MILLIS_PER_SECOND

    /**
     * Converts this millisecond timestamp to whole epoch seconds for writing to `content://mms`
     * (`Telephony.Mms.DATE` and `Telephony.Mms.DATE_SENT`), matching `MmsProvider.java:L479`.
     */
    fun toMmsProviderSeconds(): Long = value / MILLIS_PER_SECOND

    fun plusMillis(deltaMillis: Long): EpochMillis = EpochMillis(value + deltaMillis)

    fun minusMillis(deltaMillis: Long): EpochMillis = EpochMillis(value - deltaMillis)

    override fun compareTo(other: EpochMillis): Int = value.compareTo(other.value)

    companion object {
        /** Sentinel value representing an absent timestamp (e.g., unset `DATE_SENT`). */
        val ZERO: EpochMillis = EpochMillis(0L)

        /** Number of milliseconds in one second. */
        const val MILLIS_PER_SECOND: Long = 1_000L

        /**
         * Exclusive upper bound (`10_000_000_000L`, corresponding to `2286-11-20T17:46:40Z` in
         * epoch seconds or `1970-04-26T17:46:40Z` in epoch milliseconds) used to distinguish
         * standard epoch-second `content://mms` rows from legacy/OEM rows already stored in ms.
         */
        const val MMS_EPOCH_SECONDS_UPPER_BOUND: Long = 10_000_000_000L

        /**
         * Normalizes a raw `Telephony.Mms.DATE` or `Telephony.Mms.DATE_SENT` column value read
         * from `content://mms`:
         * - Positive values strictly below [MMS_EPOCH_SECONDS_UPPER_BOUND] are multiplied by `1000L`.
         * - `0L` (absent `DATE_SENT`), negative values, and values `>= 10_000_000_000L` (OEM or
         *   legacy rows already stored in milliseconds) are kept unchanged.
         */
        fun fromMmsProvider(rawTimestamp: Long): EpochMillis {
            val normalized =
                if (rawTimestamp in 1L until MMS_EPOCH_SECONDS_UPPER_BOUND) {
                    rawTimestamp * MILLIS_PER_SECOND
                } else {
                    rawTimestamp
                }
            return EpochMillis(normalized)
        }

        /**
         * Wraps a raw `Telephony.Sms.DATE` or `Telephony.Sms.DATE_SENT` value read from
         * `content://sms`, which AOSP `SmsProvider` already stores in milliseconds.
         */
        fun fromSmsProvider(rawMillis: Long): EpochMillis = EpochMillis(rawMillis)
    }
}
