package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.PassbookSmsRecord

/**
 * Reproduces the baseline SPEC.md Section 4.6 naive Passbook spend calculator prior to the
 * 5-state ledger upgrade (which treats mandate caps, 24h pre-debit alerts, and bank-to-card /
 * bank-to-wallet transfers as immediate posted debits while only skipping failed/declined
 * alerts, credit receipts, and exact 12-digit RRN duplicates).
 */
object BaselineSpec46Simulator {
    private val FAILED_REGEX = Regex("\\b(failed|declined|unsuccessful|could not be processed|timed out)\\b", RegexOption.IGNORE_CASE)
    private val CREDIT_RECEIPT_REGEX = Regex("\\b(payment of .* received|credited to)\\b", RegexOption.IGNORE_CASE)
    private val AMOUNT_REGEX = Regex("(?:inr|rs\\.?|₹)\\s*([0-9,]+(?:\\.[0-9]{1,2})?)", RegexOption.IGNORE_CASE)
    private val RRN_REGEX =
        Regex("(?:upi\\s*ref(?:\\s*no\\.?)?|rrn|ref(?:\\s*no\\.?)?|utr)\\s*[:#-]?\\s*(\\d{12})\\b", RegexOption.IGNORE_CASE)

    fun simulateNaiveMonthlySpendPaise(messages: List<PassbookSmsRecord>): Long {
        val seenRrns = mutableSetOf<String>()
        var totalPaise = 0L

        for (sms in messages.sortedBy { it.timestampEpochMillis }) {
            val body = sms.body
            if (FAILED_REGEX.containsMatchIn(body)) continue
            if (CREDIT_RECEIPT_REGEX.containsMatchIn(body)) continue

            val rrn = RRN_REGEX.find(body)?.groupValues?.getOrNull(1)
            if (rrn != null && !seenRrns.add(rrn)) continue

            val amountStr = AMOUNT_REGEX.find(body)?.groupValues?.getOrNull(1) ?: continue
            val rupees = amountStr.replace(",", "").toDoubleOrNull() ?: continue
            totalPaise += kotlin.math.round(rupees * 100.0).toLong()
        }
        return totalPaise
    }
}
