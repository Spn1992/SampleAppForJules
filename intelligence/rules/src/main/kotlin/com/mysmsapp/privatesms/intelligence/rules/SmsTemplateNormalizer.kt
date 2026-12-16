package com.mysmsapp.privatesms.intelligence.rules

import com.mysmsapp.privatesms.core.model.MessageLabel
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/**
 * Deterministically normalizes SMS body templates by masking URLs, dates, times,
 * currency amounts, masked account/card numbers, and digit sequences, then hashes
 * the normalized template structure for privacy-safe scoped rule matching.
 */
object SmsTemplateNormalizer {
    // 1. Explicit http(s) URLs and bare short-links (e.g. hdfcbk.io/pl, bit.ly/xyz12)
    private val URL_REGEX =
        Regex(
            "(?:https?://\\S+|\\b[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.(?:in|com|io|co|org|net|gov|me|ly|gl|link|page|app)(?:/\\S*)?)",
        )

    // 2. Numeric & named-month dates (e.g. 05-12-2026, 05/12/26, 05-Dec-2026, Dec 05, 2026)
    private val DATE_REGEX =
        Regex(
            "(?:\\b\\d{1,2}[/-]\\d{1,2}[/-]\\d{2,4}\\b|\\b\\d{1,2}[\\s-](?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*[\\s,-]*\\d{2,4}\\b|\\b(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\\s+\\d{1,2},?\\s+\\d{2,4}\\b)",
        )

    // 3. Clock times (e.g. 10:14 AM, 23:45:10)
    private val TIME_REGEX =
        Regex(
            "\\b\\d{1,2}:\\d{2}(?::\\d{2})?(?:\\s*(?:am|pm|hrs|ist))?\\b",
        )

    // 4. Currency amounts (e.g. Rs. 5,00,000, INR 18,450.00, ₹999)
    private val AMOUNT_REGEX =
        Regex(
            "(?:(?:rs\\.?|inr|₹)\\s*[\\d,]+(?:\\.\\d{1,2})?|[\\d,]+(?:\\.\\d{1,2})?\\s*(?:rs\\.?|inr|₹))",
        )

    // 5. Masked account / card tokens (e.g. XX4821, xx1902, **4321, XXXXX1234)
    private val MASKED_ACCOUNT_REGEX =
        Regex(
            "\\b(?:[x*]{1,8}\\d{2,6}|\\d{2}[x*]{2,8}\\d{2,4})\\b",
        )

    // 6. Any remaining alphanumeric token containing digits (OTPs, refs, percentages, limits, IDs)
    private val DIGIT_TOKEN_REGEX =
        Regex(
            "\\b[a-z]*\\d+[a-z0-9]*%?\\b",
        )

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val PUNCT_CLEANUP_REGEX = Regex("[^a-zA-Z0-9<>\\s&*-]")
    private val HEX_CHARS = "0123456789abcdef".toCharArray()
    private val SHA256_DIGEST = ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }

    fun normalizeStructure(rawBody: String): String {
        var step = rawBody.lowercase(Locale.ROOT).trim()
        if ('.' in step || ':' in step) {
            step = URL_REGEX.replace(step, " <URL> ")
        }
        if (containsAsciiDigit(step)) {
            step = DATE_REGEX.replace(step, " <DATE> ")
            if (':' in step) {
                step = TIME_REGEX.replace(step, " <TIME> ")
            }
            step = AMOUNT_REGEX.replace(step, " <AMT> ")
            step = MASKED_ACCOUNT_REGEX.replace(step, " <ACCT> ")
            step = DIGIT_TOKEN_REGEX.replace(step, " <NUM> ")
        }
        step = PUNCT_CLEANUP_REGEX.replace(step, " ")
        step = WHITESPACE_REGEX.replace(step, " ").trim()
        return step
    }

    private fun containsAsciiDigit(value: String): Boolean {
        for (i in value.indices) {
            if (value[i] in '0'..'9') return true
        }
        return false
    }

    /**
     * Computes a deterministic 64-char SHA-256 hex digest of the normalized template structure.
     */
    fun computeTemplateHash(rawBody: String): String {
        val normalized = normalizeStructure(rawBody)
        return sha256Hex(normalized)
    }

    /**
     * Computes a composite scoped-rule key combining sender, normalized template structure,
     * and sorted intent labels (Requirement 9).
     */
    fun computeScopedSimilarKey(
        normalizedSender: String,
        normalizedTemplateHash: String,
        intentLabels: Set<MessageLabel>,
    ): String {
        val canonicalLabels = intentLabels.map { it.name }.sorted().joinToString(",")
        return sha256Hex("${normalizedSender.uppercase(Locale.ROOT)}|$normalizedTemplateHash|$canonicalLabels")
    }

    private fun sha256Hex(input: String): String {
        val digest = SHA256_DIGEST.get() ?: MessageDigest.getInstance("SHA-256")
        digest.reset()
        val bytes = digest.digest(input.toByteArray(StandardCharsets.UTF_8))
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val unsigned = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[unsigned ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[unsigned and 0x0F]
        }
        return String(chars)
    }
}
