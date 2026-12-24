package com.mysmsapp.privatesms.core.telephony.schedule

import com.mysmsapp.privatesms.core.telephony.SmsEncoding
import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsSegmentSplitterTest {
    @Test
    fun `backtick forces UCS-2 detection and splits using 70 and 67 code unit limits`() {
        val singleLimitBody = "`" + "a".repeat(69)
        assertTrue(SmsSegmentSplitter.isUnicodeUcs2(singleLimitBody))
        assertEquals(70, singleLimitBody.length)

        val singleSlices = SmsSegmentSplitter.split(singleLimitBody)
        assertEquals(1, singleSlices.size)
        assertEquals(0, singleSlices[0].charStartOffset)
        assertEquals(70, singleSlices[0].charEndOffset)
        assertEquals(singleLimitBody, singleSlices[0].text)

        val multiBody = "`" + "a".repeat(70)
        assertEquals(71, multiBody.length)

        val multiSlices = SmsSegmentSplitter.split(multiBody)
        assertEquals(2, multiSlices.size)
        assertEquals(listOf(67, 4), multiSlices.map { it.text.length })
        assertContiguousSlices(multiBody, multiSlices)
    }

    @Test
    fun `extended GSM-7 symbols count as 2 septets across 160 and 153 limits`() {
        val extendedSymbols = "^{}\\[~]|€"
        assertFalse(SmsSegmentSplitter.isUnicodeUcs2(extendedSymbols))
        for (ch in extendedSymbols) {
            assertEquals(2, SmsSegmentCounter.gsm7SeptetWeight(ch))
        }

        // 80 extended symbols = 160 septets -> fits in a single GSM-7 segment
        val singleExtended = "€".repeat(80)
        assertEquals(160, SmsSegmentCounter.gsm7SeptetCount(singleExtended))
        val singleSlices = SmsSegmentSplitter.split(singleExtended)
        assertEquals(1, singleSlices.size)
        assertEquals(singleExtended, singleSlices[0].text)

        // 81 extended symbols = 162 septets -> splits into 76 chars (152 septets) + 5 chars (10 septets)
        val multiExtended = "€".repeat(81)
        assertEquals(162, SmsSegmentCounter.gsm7SeptetCount(multiExtended))
        val multiSlices = SmsSegmentSplitter.split(multiExtended)
        assertEquals(2, multiSlices.size)
        assertEquals(listOf(152, 10), multiSlices.map { SmsSegmentCounter.gsm7SeptetCount(it.text) })
        assertEquals(listOf(76, 5), multiSlices.map { it.text.length })
        assertContiguousSlices(multiExtended, multiSlices)
    }

    @Test
    fun `2-septet extended character at septet 152 rolls over into next segment without splitting`() {
        // 152 basic chars + 1 extended char (2 septets) + 10 basic chars = 164 septets (> 160)
        val body = "a".repeat(152) + "€" + "b".repeat(10)
        assertFalse(SmsSegmentSplitter.isUnicodeUcs2(body))
        assertEquals(164, SmsSegmentCounter.gsm7SeptetCount(body))

        val slices = SmsSegmentSplitter.split(body)
        assertEquals(2, slices.size)
        assertEquals("a".repeat(152), slices[0].text)
        assertEquals(152, SmsSegmentCounter.gsm7SeptetCount(slices[0].text))
        assertEquals("€" + "b".repeat(10), slices[1].text)
        assertEquals(12, SmsSegmentCounter.gsm7SeptetCount(slices[1].text))
        assertContiguousSlices(body, slices)
    }

    @Test
    fun `2-septet extended character at septet 151 stays in first segment filling 153 septets`() {
        // 151 basic chars + 1 extended char (2 septets) + 10 basic chars = 163 septets (> 160)
        val body = "a".repeat(151) + "{" + "b".repeat(10)
        assertFalse(SmsSegmentSplitter.isUnicodeUcs2(body))
        assertEquals(163, SmsSegmentCounter.gsm7SeptetCount(body))

        val slices = SmsSegmentSplitter.split(body)
        assertEquals(2, slices.size)
        assertEquals("a".repeat(151) + "{", slices[0].text)
        assertEquals(153, SmsSegmentCounter.gsm7SeptetCount(slices[0].text))
        assertEquals("b".repeat(10), slices[1].text)
        assertEquals(10, SmsSegmentCounter.gsm7SeptetCount(slices[1].text))
        assertContiguousSlices(body, slices)
    }

    @Test
    fun `splitter matches SmsSegmentCounter deterministic encoding and segment counts`() {
        val samples =
            listOf(
                "Hello world",
                "a".repeat(160),
                "a".repeat(161),
                "a".repeat(152) + "€" + "b".repeat(10),
                "^{}\\[~]|€".repeat(18),
                "`" + "x".repeat(69),
                "`" + "x".repeat(70),
                "£¥èéùìòÇ€".repeat(10),
                "न".repeat(70),
                "न".repeat(71),
                "A".repeat(66) + "😊...",
            )

        for (sample in samples) {
            val metrics = SmsSegmentCounter.calculateDeterministicFallback(sample)
            val slices = SmsSegmentSplitter.split(sample)
            val isUnicode = SmsSegmentSplitter.isUnicodeUcs2(sample)

            assertEquals(
                "Encoding mismatch for sample length=${sample.length}",
                metrics.encoding == SmsEncoding.UCS_2,
                isUnicode,
            )
            assertEquals(
                "Segment count mismatch for sample length=${sample.length}",
                metrics.segmentCount,
                slices.size,
            )
            assertContiguousSlices(sample, slices)
        }
    }

    @Test
    fun `UCS-2 splitting preserves surrogate pairs and standard ASCII and Hindi boundaries`() {
        // 66 ASCII chars + 2-unit emoji + 3 ASCII chars = 71 UTF-16 units (> 70)
        val emojiBoundary = "A".repeat(66) + "😊..."
        assertTrue(SmsSegmentSplitter.isUnicodeUcs2(emojiBoundary))
        val emojiSlices = SmsSegmentSplitter.split(emojiBoundary)
        assertEquals(2, emojiSlices.size)
        assertEquals(66, emojiSlices[0].text.length)
        assertFalse(Character.isHighSurrogate(emojiSlices[0].text.last()))
        assertFalse(Character.isLowSurrogate(emojiSlices[1].text.first()))
        assertTrue(emojiSlices.all { it.text.length <= 67 })
        assertContiguousSlices(emojiBoundary, emojiSlices)

        // Standard ASCII 160 / 161
        assertEquals(1, SmsSegmentSplitter.split("A".repeat(160)).size)
        val ascii161 = SmsSegmentSplitter.split("A".repeat(161))
        assertEquals(listOf(153, 8), ascii161.map { it.text.length })
        assertContiguousSlices("A".repeat(161), ascii161)

        // Standard Hindi 70 / 140
        assertEquals(1, SmsSegmentSplitter.split("न".repeat(70)).size)
        val hindi140 = SmsSegmentSplitter.split("न".repeat(140))
        assertEquals(listOf(67, 67, 6), hindi140.map { it.text.length })
        assertContiguousSlices("न".repeat(140), hindi140)
    }

    private fun assertContiguousSlices(
        expectedBody: String,
        slices: List<SmsSegmentSlice>,
    ) {
        var cursor = 0
        slices.forEachIndexed { index, slice ->
            assertEquals(index, slice.partIndex)
            assertEquals(slices.size, slice.totalParts)
            assertEquals(cursor, slice.charStartOffset)
            assertEquals(cursor + slice.text.length, slice.charEndOffset)
            assertEquals(expectedBody.substring(slice.charStartOffset, slice.charEndOffset), slice.text)
            cursor = slice.charEndOffset
        }
        assertEquals(expectedBody.length, cursor)
        assertEquals(expectedBody, slices.joinToString(separator = "") { it.text })
    }
}
