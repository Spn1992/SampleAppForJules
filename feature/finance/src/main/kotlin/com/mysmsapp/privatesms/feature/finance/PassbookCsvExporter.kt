package com.mysmsapp.privatesms.feature.finance

import androidx.annotation.StringRes
import com.mysmsapp.privatesms.core.common.CsvSanitizer
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import java.io.BufferedWriter
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.time.Instant
import kotlin.math.abs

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
        "occurred_at_utc,merchant,category,direction,amount_inr,linked_refund_inr,net_spend_inr,institution,account_kind,account_last4,payment_rail,state,rrn"

    @Suppress("LongParameterList")
    fun writeTransactionsToStream(
        transactions: List<FinancialTransaction>,
        outputStream: OutputStream,
        categoryOverrides: Map<String, PassbookExpenseCategory> = emptyMap(),
        categoryKeyOverrides: Map<String, PassbookCategoryKey> = emptyMap(),
        merchantCategoryRules: Map<String, PassbookCategoryKey> = emptyMap(),
        customCategories: List<PassbookCustomCategory> = emptyList(),
        refundLinks: List<RefundLink> = emptyList(),
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
    ): Int {
        val refundTotalsByDebitId = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(refundLinks)
        val refundLinkByCreditId = refundLinks.associateBy { it.refundTransactionId }
        BufferedWriter(OutputStreamWriter(outputStream, StandardCharsets.UTF_8)).use { writer ->
            writer.write(CSV_HEADER)
            writer.write("\r\n")
            transactions.forEach { txn ->
                writer.write(
                    formatTransactionRow(
                        txn = txn,
                        categoryOverrides = categoryOverrides,
                        categoryKeyOverrides = categoryKeyOverrides,
                        merchantCategoryRules = merchantCategoryRules,
                        customCategories = customCategories,
                        refundTotalsByDebitId = refundTotalsByDebitId,
                        refundLinkByCreditId = refundLinkByCreditId,
                        annotations = annotations,
                    ),
                )
                writer.write("\r\n")
            }
            writer.flush()
        }
        return transactions.size
    }

    @Suppress("LongParameterList")
    internal fun formatTransactionRow(
        txn: FinancialTransaction,
        categoryOverrides: Map<String, PassbookExpenseCategory> = emptyMap(),
        categoryKeyOverrides: Map<String, PassbookCategoryKey> = emptyMap(),
        merchantCategoryRules: Map<String, PassbookCategoryKey> = emptyMap(),
        customCategories: List<PassbookCustomCategory> = emptyList(),
        refundTotalsByDebitId: Map<String, Long> = emptyMap(),
        refundLinkByCreditId: Map<String, RefundLink> = emptyMap(),
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
    ): String {
        val occurredAtUtc = Instant.ofEpochMilli(txn.occurredAtEpochMillis).toString()
        val merchant = AccountMaskValidator.redactAccountRuns(txn.merchantDisplayName)
        val effectiveOverrideKey =
            categoryKeyOverrides[txn.id] ?: categoryOverrides[txn.id]?.let(PassbookCategoryKey::of)
        val validCustomIds = customCategories.mapTo(HashSet(customCategories.size)) { it.id }
        val resolvedKey =
            PassbookExpenseCategorizer.categorizeKey(
                txn = txn,
                categoryOverrideKey = effectiveOverrideKey,
                merchantRules = merchantCategoryRules,
                validCustomCategoryIds = validCustomIds,
            )
        val category = resolvePassbookCategory(resolvedKey, customCategories).label
        val direction = txn.direction.name
        val amountInr = formatPaiseAsDecimalRupees(txn.amountPaise)
        val rawDebitRefundPaise = refundTotalsByDebitId[txn.id] ?: 0L
        val linkedRefundPaise =
            if (txn.countsTowardMonthlySpend) {
                rawDebitRefundPaise.coerceIn(0L, txn.amountPaise.coerceAtLeast(0L))
            } else {
                refundLinkByCreditId[txn.id]?.appliedAmountPaise ?: 0L
            }
        val netSpendPaise = effectiveSpendPaise(txn, annotations[txn.id], rawDebitRefundPaise)
        val linkedRefundInr = formatPaiseAsDecimalRupees(linkedRefundPaise)
        val netSpendInr = formatPaiseAsDecimalRupees(netSpendPaise)
        val institution = AccountMaskValidator.redactAccountRuns(txn.institution)
        val accountKind = txn.accountKind.name
        val maskedLast4 = "····${AccountMaskValidator.requireMaskedLast4(txn.last4)}"
        val paymentRail = txn.paymentRail.name
        val state = txn.state.name
        val rrn = txn.rrn.orEmpty()

        return CsvSanitizer.escapeCsvRow(
            occurredAtUtc,
            merchant,
            category,
            direction,
            amountInr,
            linkedRefundInr,
            netSpendInr,
            institution,
            accountKind,
            maskedLast4,
            paymentRail,
            state,
            rrn,
        )
    }

    internal fun formatPaiseAsDecimalRupees(amountPaise: Long): String {
        val sign = if (amountPaise < 0L) "-" else ""
        val absPaise = abs(amountPaise)
        val whole = absPaise / 100L
        val fraction = absPaise % 100L
        return if (fraction < 10L) {
            "$sign$whole.0$fraction"
        } else {
            "$sign$whole.$fraction"
        }
    }
}
