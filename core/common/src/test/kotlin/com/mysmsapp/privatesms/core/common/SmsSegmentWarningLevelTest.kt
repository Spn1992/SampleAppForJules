package com.mysmsapp.privatesms.core.common

import org.junit.Assert.assertEquals
import org.junit.Test

class SmsSegmentWarningLevelTest {
    @Test
    fun resolveSmsSegmentWarningLevel_emptyDraftReturnsNone() {
        assertEquals(
            SmsSegmentWarningLevel.NONE,
            resolveSmsSegmentWarningLevel(charCount = 0, segmentCount = 0, isUcs2 = false),
        )
        assertEquals(
            SmsSegmentWarningLevel.NONE,
            resolveSmsSegmentWarningLevel(charCount = 0, segmentCount = 2, isUcs2 = true),
        )
    }

    @Test
    fun resolveSmsSegmentWarningLevel_singleSegmentGsm7ReturnsNone() {
        assertEquals(
            SmsSegmentWarningLevel.NONE,
            resolveSmsSegmentWarningLevel(charCount = 160, segmentCount = 1, isUcs2 = false),
        )
    }

    @Test
    fun resolveSmsSegmentWarningLevel_multipartGsm7ReturnsMultipart() {
        assertEquals(
            SmsSegmentWarningLevel.MULTIPART,
            resolveSmsSegmentWarningLevel(charCount = 170, segmentCount = 2, isUcs2 = false),
        )
    }

    @Test
    fun resolveSmsSegmentWarningLevel_ucs2ReturnsUcs2ForSingleAndMultipart() {
        assertEquals(
            SmsSegmentWarningLevel.UCS2,
            resolveSmsSegmentWarningLevel(charCount = 12, segmentCount = 1, isUcs2 = true),
        )
        assertEquals(
            SmsSegmentWarningLevel.UCS2,
            resolveSmsSegmentWarningLevel(charCount = 90, segmentCount = 2, isUcs2 = true),
        )
    }
}
