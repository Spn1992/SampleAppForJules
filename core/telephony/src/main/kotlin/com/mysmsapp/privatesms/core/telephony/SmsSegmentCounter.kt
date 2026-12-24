package com.mysmsapp.privatesms.core.telephony

import android.telephony.SmsMessage

/**
 * Character encoding used for SMS segmentation.
 */
enum class SmsEncoding {
    GSM_7,
    UCS_2,
}

/**
 * Result of computing SMS length and segment count for a draft body.
 */
data class SmsSegmentMetrics(
    val charCount: Int,
    val segmentCount: Int,
    val remainingInCurrentSegment: Int,
    val encoding: SmsEncoding,
) {
    /**
     * Plain-language encoding label suitable for user-facing SMS counter copy.
     */
    fun plainEncodingLabel(): String = if (encoding == SmsEncoding.UCS_2) "Unicode" else "Standard"

    fun formatSummary(includeRemaining: Boolean = false): String =
        formatSummary(includeRemaining = includeRemaining, usePlainEncodingLabel = false)

    /**
     * Formats an SMS segment summary using plain-language encoding labels (`Standard` / `Unicode`)
     * instead of raw protocol acronyms (`GSM-7` / `UCS-2`).
     */
    fun formatUserSummary(includeRemaining: Boolean = false): String =
        formatSummary(includeRemaining = includeRemaining, usePlainEncodingLabel = true)

    private fun formatSummary(
        includeRemaining: Boolean,
        usePlainEncodingLabel: Boolean,
    ): String {
        if (charCount == 0) {
            return "0 chars · 0 SMS"
        }
        val encodingLabel =
            if (usePlainEncodingLabel) {
                plainEncodingLabel()
            } else if (encoding == SmsEncoding.UCS_2) {
                "UCS-2"
            } else {
                "GSM-7"
            }
        return if (includeRemaining) {
            "$charCount chars · $remainingInCurrentSegment left · $segmentCount SMS ($encodingLabel)"
        } else {
            "$charCount chars · $segmentCount SMS ($encodingLabel)"
        }
    }
}

/**
 * Shared SMS segment counter backed by [SmsMessage.calculateLength] for 160/153-char GSM-7
 * and 70/67-char UCS-2 encoding, with a deterministic fallback for non-Android JVM environments.
 */
object SmsSegmentCounter {
    private const val GSM7_SINGLE_LIMIT = 160
    private const val GSM7_MULTIPART_LIMIT = 153
    private const val UCS2_SINGLE_LIMIT = 70
    private const val UCS2_MULTIPART_LIMIT = 67

    private const val GSM7_EXTENDED_CHARS = "^{}\\[~]|€"

    fun calculate(body: String): SmsSegmentMetrics {
        if (body.isEmpty()) {
            return SmsSegmentMetrics(
                charCount = 0,
                segmentCount = 0,
                remainingInCurrentSegment = GSM7_SINGLE_LIMIT,
                encoding = SmsEncoding.GSM_7,
            )
        }

        val platformResult =
            runCatching {
                SmsMessage.calculateLength(body, false)
            }.getOrNull()

        if (platformResult != null && platformResult.size >= 4 && platformResult[0] > 0) {
            val segments = platformResult[0]
            val codeUnitsUsed = platformResult[1]
            val remaining = platformResult[2].coerceAtLeast(0)
            val encoding =
                if (platformResult[3] == SmsMessage.ENCODING_16BIT) {
                    SmsEncoding.UCS_2
                } else {
                    SmsEncoding.GSM_7
                }
            return SmsSegmentMetrics(
                charCount = body.length.coerceAtLeast(codeUnitsUsed.coerceAtMost(body.length)),
                segmentCount = segments,
                remainingInCurrentSegment = remaining,
                encoding = encoding,
            )
        }

        return calculateDeterministicFallback(body)
    }

    internal fun calculateDeterministicFallback(body: String): SmsSegmentMetrics {
        if (body.isEmpty()) {
            return SmsSegmentMetrics(
                charCount = 0,
                segmentCount = 0,
                remainingInCurrentSegment = GSM7_SINGLE_LIMIT,
                encoding = SmsEncoding.GSM_7,
            )
        }

        val isUcs2 = requiresUcs2(body)
        if (isUcs2) {
            val codeUnits = body.length
            val segments =
                if (codeUnits <= UCS2_SINGLE_LIMIT) {
                    1
                } else {
                    ((codeUnits - 1) / UCS2_MULTIPART_LIMIT) + 1
                }
            val capacity = if (segments == 1) UCS2_SINGLE_LIMIT else segments * UCS2_MULTIPART_LIMIT
            return SmsSegmentMetrics(
                charCount = body.length,
                segmentCount = segments,
                remainingInCurrentSegment = (capacity - codeUnits).coerceAtLeast(0),
                encoding = SmsEncoding.UCS_2,
            )
        }

        val septets = gsm7SeptetCount(body)
        val segments =
            if (septets <= GSM7_SINGLE_LIMIT) {
                1
            } else {
                ((septets - 1) / GSM7_MULTIPART_LIMIT) + 1
            }
        val capacity = if (segments == 1) GSM7_SINGLE_LIMIT else segments * GSM7_MULTIPART_LIMIT
        return SmsSegmentMetrics(
            charCount = body.length,
            segmentCount = segments,
            remainingInCurrentSegment = (capacity - septets).coerceAtLeast(0),
            encoding = SmsEncoding.GSM_7,
        )
    }

    internal fun requiresUcs2(text: String): Boolean {
        for (ch in text) {
            if (!isGsm7Char(ch)) return true
        }
        return false
    }

    internal fun gsm7SeptetWeight(ch: Char): Int = if (ch in GSM7_EXTENDED_CHARS) 2 else 1

    internal fun gsm7SeptetCount(text: String): Int {
        var septets = 0
        for (ch in text) {
            septets += gsm7SeptetWeight(ch)
        }
        return septets
    }

    private fun isGsm7Char(ch: Char): Boolean {
        val code = ch.code
        if (code in 0x20..0x7E && ch != '`') return true
        if (ch == '\n' || ch == '\r') return true
        return ch in "£¥èéùìòÇØøÅåΔ_ΦΓΛΩΠΨΣΘΞÆæßÉ¤¡ÄÖÑÜ§¿äöñüà€"
    }
}
