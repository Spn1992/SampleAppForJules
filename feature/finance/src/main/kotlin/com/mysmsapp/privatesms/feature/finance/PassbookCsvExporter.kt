package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import java.io.BufferedWriter
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Locale

enum class PassbookCsvExportScope(
    val label: String,
) {
    ACTIVE_FILTERED("Active filtered view"),
    FULL_SETTLED("All settled transactions"),
}

data class PassbookCsvExportResult(
    val exportedCount: Int,
    val scope: PassbookCsvExportScope,
)

/**
 * RFC 4180 CSV exporter for finance passbook transactions.
 *
 * Security guardrail: strictly emits masked `last4` digits only (`····1234`) and redacts any
 * accidental 6–19 digit account/card runs in merchant or institution text.
 */
object PassbookCsvExporter {
    const val CSV_HEADER =
        "occurred_at_utc,merchant,category,direction,amount_inr,institution,account_kind,account_last4,payment_rail,state,rrn"

    fun formatTransactionsToCsv(transactions: List<FinancialTransaction>): String {
        val sb = StringBuilder()
        sb.append(CSV_HEADER).append("\r\n")
        transactions.forEach { txn ->
            sb.append(formatTransactionRow(txn)).append("\r\n")
        }
        return sb.toString()
    }

    fun writeTransactionsToStream(
        transactions: List<FinancialTransaction>,
        outputStream: OutputStream,
    ): Int {
        BufferedWriter(OutputStreamWriter(outputStream, StandardCharsets.UTF_8)).use { writer ->
            writer.write(CSV_HEADER)
            writer.write("\r\n")
            transactions.forEach { txn ->
                writer.write(formatTransactionRow(txn))
                writer.write("\r\n")
            }
            writer.flush()
        }
        return transactions.size
    }

    internal fun formatTransactionRow(txn: FinancialTransaction): String {
        val occurredAtUtc = Instant.ofEpochMilli(txn.occurredAtEpochMillis).toString()
        val merchant = AccountMaskValidator.redactAccountRuns(txn.merchantDisplayName)
        val category = PassbookExpenseCategorizer.categorize(txn).label
        val direction = txn.direction.name
        val amountInr = String.format(Locale.US, "%.2f", txn.amountPaise / 100.0)
        val institution = AccountMaskValidator.redactAccountRuns(txn.institution)
        val accountKind = txn.accountKind.name
        val maskedLast4 = "····${AccountMaskValidator.requireMaskedLast4(txn.last4)}"
        val paymentRail = txn.paymentRail.name
        val state = txn.state.name
        val rrn = txn.rrn.orEmpty()

        return listOf(
            occurredAtUtc,
            merchant,
            category,
            direction,
            amountInr,
            institution,
            accountKind,
            maskedLast4,
            paymentRail,
            state,
            rrn,
        ).joinToString(separator = ",", transform = ::escapeCsvCell)
    }

    /**
     * RFC 4180 field escaping: wraps any field containing `,`, `"`, `\r`, or `\n` in double quotes
     * and doubles any embedded `"` characters.
     */
    internal fun escapeCsvCell(raw: String): String {
        val needsQuoting =
            raw.indexOf(',') >= 0 ||
                raw.indexOf('"') >= 0 ||
                raw.indexOf('\n') >= 0 ||
                raw.indexOf('\r') >= 0
        if (!needsQuoting) return raw
        val escaped = raw.replace("\"", "\"\"")
        return "\"$escaped\""
    }
}
