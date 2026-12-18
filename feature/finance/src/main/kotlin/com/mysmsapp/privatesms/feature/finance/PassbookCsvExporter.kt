package com.mysmsapp.privatesms.feature.finance

import androidx.annotation.StringRes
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
    @StringRes val labelResId: Int,
) {
    ACTIVE_FILTERED("Active filtered view", R.string.passbook_csv_scope_active_filtered),
    FULL_SETTLED("All settled transactions", R.string.passbook_csv_scope_full_settled),
}

/**
 * RFC 4180 CSV exporter for finance passbook transactions.
 *
 * Security guardrail: strictly emits masked `last4` digits only (`····1234`) and redacts any
 * accidental 6–19 digit account/card runs in merchant or institution text.
 */
object PassbookCsvExporter {
    const val CSV_HEADER =
        "occurred_at_utc,merchant,category,direction,amount_inr,institution,account_kind,account_last4,payment_rail,state,rrn"

    fun formatTransactionsToCsv(
        transactions: List<FinancialTransaction>,
        categoryOverrides: Map<String, PassbookExpenseCategory> = emptyMap(),
    ): String {
        val sb = StringBuilder()
        sb.append(CSV_HEADER).append("\r\n")
        transactions.forEach { txn ->
            sb.append(formatTransactionRow(txn, categoryOverrides)).append("\r\n")
        }
        return sb.toString()
    }

    fun writeTransactionsToStream(
        transactions: List<FinancialTransaction>,
        outputStream: OutputStream,
        categoryOverrides: Map<String, PassbookExpenseCategory> = emptyMap(),
    ): Int {
        BufferedWriter(OutputStreamWriter(outputStream, StandardCharsets.UTF_8)).use { writer ->
            writer.write(CSV_HEADER)
            writer.write("\r\n")
            transactions.forEach { txn ->
                writer.write(formatTransactionRow(txn, categoryOverrides))
                writer.write("\r\n")
            }
            writer.flush()
        }
        return transactions.size
    }

    internal fun formatTransactionRow(
        txn: FinancialTransaction,
        categoryOverrides: Map<String, PassbookExpenseCategory> = emptyMap(),
    ): String {
        val occurredAtUtc = Instant.ofEpochMilli(txn.occurredAtEpochMillis).toString()
        val merchant = AccountMaskValidator.redactAccountRuns(txn.merchantDisplayName)
        val category = PassbookExpenseCategorizer.categorize(txn, categoryOverrides[txn.id]).label
        val direction = txn.direction.name
        val amountInr = String.format(Locale.ROOT, "%.2f", txn.amountPaise / 100.0)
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
     * Neutralizes spreadsheet formula injection (CSV/Excel/Sheets formulas starting with `=`, `+`,
     * `-`, `@`, `\t`, or `\r`, including after leading whitespace) by prefixing a single quote `'`,
     * then applies RFC 4180 field escaping (wrapping fields containing `,`, `"`, `\r`, or `\n` in
     * double quotes and doubling any embedded `"` characters).
     */
    internal fun escapeCsvCell(raw: String): String {
        val safe = neutralizeFormulaInjection(raw)
        val needsQuoting =
            safe.indexOf(',') >= 0 ||
                safe.indexOf('"') >= 0 ||
                safe.indexOf('\n') >= 0 ||
                safe.indexOf('\r') >= 0
        if (!needsQuoting) return safe
        val escaped = safe.replace("\"", "\"\"")
        return "\"$escaped\""
    }

    private fun neutralizeFormulaInjection(raw: String): String {
        if (raw.isEmpty()) return raw
        val firstChar = raw[0]
        val firstNonWhitespace = raw.firstOrNull { !it.isWhitespace() }
        val isDangerous =
            isFormulaTriggerChar(firstChar) ||
                (firstNonWhitespace != null && isFormulaTriggerChar(firstNonWhitespace))
        return if (isDangerous) "'$raw" else raw
    }

    private fun isFormulaTriggerChar(ch: Char): Boolean = ch == '=' || ch == '+' || ch == '-' || ch == '@' || ch == '\t' || ch == '\r'
}
