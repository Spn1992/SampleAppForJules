package com.mysmsapp.privatesms.core.common

/**
 * Warning severity for displaying SMS segment counters.
 */
enum class SmsSegmentWarningLevel {
    NONE,
    MULTIPART,
    UCS2,
}

/**
 * Determines whether an SMS draft triggers a segment-count or encoding warning.
 */
fun resolveSmsSegmentWarningLevel(
    charCount: Int,
    segmentCount: Int,
    isUcs2: Boolean,
): SmsSegmentWarningLevel =
    when {
        charCount <= 0 -> SmsSegmentWarningLevel.NONE
        isUcs2 -> SmsSegmentWarningLevel.UCS2
        segmentCount > 1 -> SmsSegmentWarningLevel.MULTIPART
        else -> SmsSegmentWarningLevel.NONE
    }
