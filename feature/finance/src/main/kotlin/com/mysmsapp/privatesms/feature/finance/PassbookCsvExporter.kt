package com.mysmsapp.privatesms.feature.finance

import androidx.annotation.StringRes
import com.mysmsapp.privatesms.core.common.CsvSanitizer
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import java.io.BufferedWriter
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.time.Instant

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
        "occurred_at_utc,merchant,category,direction,currency,amount,linked_refund,net_spend,institution,account_kind,account_last4,payment_rail,state,rrn,tags,note"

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
        val customCategoriesById = customCategories.associateBy { it.id }
        BufferedWriter(OutputStreamWriter(outputStream, Charsets.UTF_8)).use { writer ->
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
                        customCategoriesById = customCategoriesById,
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
        customCategoriesById: Map<String, PassbookCustomCategory> = customCategories.associateBy { it.id },
        refundTotalsByDebitId: Map<String, Long> = emptyMap(),
        refundLinkByCreditId: Map<String, RefundLink> = emptyMap(),
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
    ): String {
        val occurredAtUtc = Instant.ofEpochMilli(txn.occurredAtEpochMillis).toString()
        val merchant = AccountMaskValidator.redactAccountRuns(txn.merchantDisplayName)
        val effectiveOverrideKey =
            categoryKeyOverrides[txn.id] ?: categoryOverrides[txn.id]?.let(PassbookCategoryKey::of)
        val resolvedKey =
            PassbookExpenseCategorizer.categorizeKey(
                txn = txn,
                categoryOverrideKey = effectiveOverrideKey,
                merchantRules = merchantCategoryRules,
                validCustomCategoryIds = customCategoriesById.keys,
            )
        val category = resolvePassbookCategory(resolvedKey, customCategoriesById).label
        val direction = txn.direction.name
        val currency = InrCurrencyFormatter.normalizeCurrencyCode(txn.currencyCode)
        val amount = InrCurrencyFormatter.formatDecimalForCsv(txn.amountPaise, currency)
        val rawDebitRefundPaise = refundTotalsByDebitId[txn.id] ?: 0L
        val linkedRefundPaise =
            if (txn.countsTowardMonthlySpend) {
                rawDebitRefundPaise.coerceIn(0L, txn.amountPaise.coerceAtLeast(0L))
            } else {
                refundLinkByCreditId[txn.id]?.appliedAmountPaise ?: 0L
            }
        val netSpendPaise = effectiveSpendPaise(txn, annotations[txn.id], rawDebitRefundPaise)
        val linkedRefund = InrCurrencyFormatter.formatDecimalForCsv(linkedRefundPaise, currency)
        val netSpend = InrCurrencyFormatter.formatDecimalForCsv(netSpendPaise, currency)
        val institution = AccountMaskValidator.redactAccountRuns(txn.institution)
        val accountKind = txn.accountKind.name
        val maskedLast4 = "····${AccountMaskValidator.requireMaskedLast4(txn.last4)}"
        val paymentRail = txn.paymentRail.name
        val state = txn.state.name
        val rrn = txn.rrn.orEmpty()
        val annotation = annotations[txn.id]
        val tags = formatTagsForCsv(annotation)
        val note = AccountMaskValidator.redactAccountRuns(annotation?.note.orEmpty())

        return CsvSanitizer.escapeCsvRow(
            occurredAtUtc,
            merchant,
            category,
            direction,
            currency,
            amount,
            linkedRefund,
            netSpend,
            institution,
            accountKind,
            maskedLast4,
            paymentRail,
            state,
            rrn,
            tags,
            note,
        )
    }

    private fun formatTagsForCsv(annotation: TransactionAnnotation?): String =
        annotation
            ?.tags
            .orEmpty()
            .map { AccountMaskValidator.redactAccountRuns(it.trim()) }
            .filter { it.isNotEmpty() }
            .joinToString("|")
}
