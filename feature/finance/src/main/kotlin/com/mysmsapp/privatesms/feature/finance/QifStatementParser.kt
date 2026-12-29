package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.MerchantNormalizer
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.time.ZoneId
import java.util.Locale

/**
 * Redacted, masked raw QIF transaction record retained in memory during preview so the user
 * can switch between DMY and MDY date orders without re-reading the document stream.
 */
internal data class QifRawRecord(
    val startLineNumber: Int,
    val dateRaw: String,
    val amountRaw: String,
    val payeeRaw: String,
    val memoRaw: String,
    val categoryRaw: String,
    val numberRaw: String,
    val institution: String,
    val accountKind: AccountKind,
    val maskedLast4: String,
    val rawSummary: String,
)

internal data class QifDateOrderInference(
    val inferredOrder: CsvDateOrder,
    val isAmbiguous: Boolean,
)

/**
 * Offline streaming parser for QIF (Quicken Interchange Format) bank, credit-card, and cash
 * statements.
 *
 * Supports `!Account` and `!Type:` headers and `D`, `T` (with `U` fallback), `P`, `M`, `L`, `N`,
 * and `^` transaction fields. Non-transaction and investment (`!Type:Invst`) sections are skipped
 * cleanly. Enforces the 16 MiB byte cap and 50,000-row cap from [Rfc4180StreamingCsvReader].
 */
@Suppress("TooManyFunctions")
internal object QifStatementParser {
    private const val UTF8_BOM: Char = '\uFEFF'
    private const val DEFAULT_BUFFER_SIZE: Int = 8192
    private const val MAX_FIELD_CHARS: Int = 16_384
    private const val MAX_RAW_SUMMARY_CHARS: Int = 1_024
    private const val MAX_DATE_SNIPPET_CHARS: Int = 40
    private const val RRN_DIGIT_LENGTH: Int = 12
    private const val MAX_MONTH: Int = 12

    private val QIF_SLASH_OR_DASH_DATE_REGEX =
        Regex("^(\\d{1,2})([/-])(\\d{1,2})\\2(\\d{2}|\\d{4})$")
    private val SPACE_AROUND_SEP_REGEX = Regex("\\s*([/'-])\\s*")
    private val SKIPPED_SECTIONS =
        setOf("INVST", "CAT", "CLASS", "MEMORIZED", "PRICES", "SECURITY", "AUTOSWITCH")

    private class AccountContext {
        var institution: String = PassbookCsvImportEngine.DEFAULT_IMPORTED_INSTITUTION
        var accountKind: AccountKind = AccountKind.BANK_ACCOUNT
        var maskedLast4: String = AccountMaskValidator.requireMaskedLast4("0000")
    }

    private class MutableQifRecord(
        val startLineNumber: Int,
    ) {
        var dateRaw: String = ""
        var amountRaw: String = ""
        var altAmountRaw: String = ""
        var payeeRaw: String = ""
        var memoRaw: String = ""
        var categoryRaw: String = ""
        var numberRaw: String = ""

        fun isEmpty(): Boolean =
            dateRaw.isEmpty() &&
                amountRaw.isEmpty() &&
                altAmountRaw.isEmpty() &&
                payeeRaw.isEmpty() &&
                memoRaw.isEmpty() &&
                categoryRaw.isEmpty() &&
                numberRaw.isEmpty()

        fun toRawRecord(ctx: AccountContext): QifRawRecord {
            val effectiveAmount = amountRaw.ifBlank { altAmountRaw }
            val parts =
                buildList {
                    if (dateRaw.isNotEmpty()) add("D$dateRaw")
                    if (effectiveAmount.isNotEmpty()) add("T$effectiveAmount")
                    if (payeeRaw.isNotEmpty()) add("P$payeeRaw")
                    if (memoRaw.isNotEmpty()) add("M$memoRaw")
                    if (categoryRaw.isNotEmpty()) add("L$categoryRaw")
                    if (numberRaw.isNotEmpty()) add("N$numberRaw")
                }
            return QifRawRecord(
                startLineNumber = startLineNumber,
                dateRaw = dateRaw,
                amountRaw = effectiveAmount,
                payeeRaw = AccountMaskValidator.redactAccountRuns(payeeRaw),
                memoRaw = AccountMaskValidator.redactAccountRuns(memoRaw),
                categoryRaw = AccountMaskValidator.redactAccountRuns(categoryRaw),
                numberRaw = numberRaw,
                institution = ctx.institution,
                accountKind = ctx.accountKind,
                maskedLast4 = AccountMaskValidator.requireMaskedLast4(ctx.maskedLast4),
                rawSummary = AccountMaskValidator.redactAccountRuns(parts.joinToString("; ").take(MAX_RAW_SUMMARY_CHARS)),
            )
        }
    }

    private enum class SectionMode {
        TRANSACTIONS,
        ACCOUNT_HEADER,
        SKIPPED,
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod", "NestedBlockDepth")
    fun readRawRecords(
        inputStream: InputStream,
        maxRows: Int = Rfc4180StreamingCsvReader.MAX_ROWS,
        maxBytes: Long = Rfc4180StreamingCsvReader.MAX_TOTAL_INPUT_BYTES,
        maxTotalInputChars: Long = Rfc4180StreamingCsvReader.MAX_TOTAL_INPUT_CHARS,
    ): List<QifRawRecord> {
        val bounded = Rfc4180StreamingCsvReader.boundedInputStream(inputStream = inputStream, maxBytes = maxBytes)
        val records = ArrayList<QifRawRecord>()
        val accountCtx = AccountContext()
        var mode = SectionMode.TRANSACTIONS
        var activeRecord: MutableQifRecord? = null
        var pendingAccountName = ""
        var pendingAccountType = ""
        var pendingAccountDesc = ""

        fun commitActiveRecord() {
            val rec = activeRecord ?: return
            activeRecord = null
            if (rec.isEmpty()) return
            if (records.size >= maxRows) {
                throw CsvInputLimitExceededException(
                    "QIF statement exceeds maximum transaction limit of $maxRows",
                )
            }
            records.add(rec.toRawRecord(accountCtx))
        }

        fun commitAccountBlock() {
            if (pendingAccountName.isNotBlank()) {
                accountCtx.institution = AccountMaskValidator.redactAccountRuns(pendingAccountName.trim())
                val extracted = PassbookCsvImportEngine.extractSafeLast4OrUnknown(pendingAccountName)
                if (extracted != "0000" || pendingAccountDesc.isBlank()) {
                    accountCtx.maskedLast4 = extracted
                }
            }
            if (accountCtx.maskedLast4 == "0000" && pendingAccountDesc.isNotBlank()) {
                accountCtx.maskedLast4 = PassbookCsvImportEngine.extractSafeLast4OrUnknown(pendingAccountDesc)
            }
            if (pendingAccountType.isNotBlank()) {
                accountCtx.accountKind = mapQifAccountType(pendingAccountType)
            }
            pendingAccountName = ""
            pendingAccountType = ""
            pendingAccountDesc = ""
        }

        BufferedReader(InputStreamReader(bounded, Charsets.UTF_8), DEFAULT_BUFFER_SIZE).use { reader ->
            var totalCharsRead = 0L
            var lineNumber = 0
            var isFirstLine = true

            while (true) {
                val rawLine = reader.readLine() ?: break
                lineNumber++
                totalCharsRead += rawLine.length.toLong() + 1L
                if (totalCharsRead > maxTotalInputChars) {
                    throw CsvInputLimitExceededException(
                        "QIF input exceeds maximum character limit of $maxTotalInputChars",
                    )
                }
                val line =
                    if (isFirstLine) {
                        isFirstLine = false
                        rawLine.removePrefix(UTF8_BOM.toString())
                    } else {
                        rawLine
                    }.trimEnd()

                if (line.isBlank()) continue

                if (line.startsWith("!")) {
                    commitActiveRecord()
                    val header = line.drop(1).trim()
                    val upperHeader = header.uppercase(Locale.US)
                    when {
                        upperHeader.startsWith("ACCOUNT") -> {
                            mode = SectionMode.ACCOUNT_HEADER
                            pendingAccountName = ""
                            pendingAccountType = ""
                            pendingAccountDesc = ""
                        }
                        upperHeader.startsWith("TYPE:") -> {
                            val typeName = header.substringAfter(':').trim()
                            val upperType = typeName.uppercase(Locale.US)
                            if (upperType in SKIPPED_SECTIONS) {
                                mode = SectionMode.SKIPPED
                            } else {
                                mode = SectionMode.TRANSACTIONS
                                accountCtx.accountKind = mapQifAccountType(typeName)
                            }
                        }
                        upperHeader.startsWith("OPTION:") || upperHeader.startsWith("CLEAR:") -> {
                            // Metadata directives; leave current mode unchanged.
                        }
                        else -> {
                            mode = SectionMode.SKIPPED
                        }
                    }
                    continue
                }

                val code = line[0]
                val value = line.drop(1).trim().take(MAX_FIELD_CHARS)

                when (mode) {
                    SectionMode.SKIPPED -> Unit
                    SectionMode.ACCOUNT_HEADER -> {
                        when (code) {
                            'N', 'n' -> pendingAccountName = value
                            'T', 't' -> pendingAccountType = value
                            'D', 'd' -> pendingAccountDesc = value
                            '^' -> {
                                commitAccountBlock()
                                mode = SectionMode.TRANSACTIONS
                            }
                        }
                    }
                    SectionMode.TRANSACTIONS -> {
                        if (code == '^') {
                            commitActiveRecord()
                        } else {
                            val rec = activeRecord ?: MutableQifRecord(startLineNumber = lineNumber).also { activeRecord = it }
                            when (code) {
                                'D', 'd' -> rec.dateRaw = value
                                'T', 't' -> rec.amountRaw = value
                                'U', 'u' -> rec.altAmountRaw = value
                                'P', 'p' -> rec.payeeRaw = value
                                'M', 'm' -> rec.memoRaw = value
                                'L', 'l' -> rec.categoryRaw = value
                                'N', 'n' -> rec.numberRaw = value
                                else -> Unit // Ignore cleared status (C), address (A), and split lines (S/E/$).
                            }
                        }
                    }
                }
            }
        }

        if (mode == SectionMode.TRANSACTIONS) {
            commitActiveRecord()
        }
        return records
    }

    private enum class DateVote {
        DMY,
        MDY,
        AMBIGUOUS,
        NONE,
    }

    fun inferDateOrder(records: List<QifRawRecord>): QifDateOrderInference {
        var dmyEvidence = 0
        var mdyEvidence = 0
        var ambiguousCount = 0

        for (record in records) {
            when (classifyDateOrderVote(record.dateRaw)) {
                DateVote.DMY -> dmyEvidence++
                DateVote.MDY -> mdyEvidence++
                DateVote.AMBIGUOUS -> ambiguousCount++
                DateVote.NONE -> Unit
            }
        }

        val inferredOrder = if (mdyEvidence > dmyEvidence) CsvDateOrder.MDY else CsvDateOrder.DMY
        val isAmbiguous =
            (dmyEvidence == 0 && mdyEvidence == 0 && ambiguousCount > 0) ||
                (dmyEvidence > 0 && mdyEvidence > 0)
        return QifDateOrderInference(
            inferredOrder = inferredOrder,
            isAmbiguous = isAmbiguous,
        )
    }

    private fun classifyDateOrderVote(dateRaw: String): DateVote {
        val match = QIF_SLASH_OR_DASH_DATE_REGEX.matchEntire(normalizeQifDate(dateRaw)) ?: return DateVote.NONE
        val first = match.groupValues[1].toIntOrNull() ?: return DateVote.NONE
        val second = match.groupValues[3].toIntOrNull() ?: return DateVote.NONE
        return when {
            first > MAX_MONTH && second in 1..MAX_MONTH -> DateVote.DMY
            second > MAX_MONTH && first in 1..MAX_MONTH -> DateVote.MDY
            first in 1..MAX_MONTH && second in 1..MAX_MONTH && first != second -> DateVote.AMBIGUOUS
            else -> DateVote.NONE
        }
    }

    fun buildCandidatesAndErrors(
        records: List<QifRawRecord>,
        dateOrder: CsvDateOrder,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Pair<List<CsvParsedRowCandidate>, List<CsvRowValidationError>> {
        val candidates = ArrayList<CsvParsedRowCandidate>(records.size)
        val errors = ArrayList<CsvRowValidationError>()

        for (record in records) {
            when (val outcome = parseRecord(record, dateOrder, zoneId)) {
                is ParseOutcome.Valid -> candidates.add(outcome.candidate)
                is ParseOutcome.Error ->
                    errors.add(
                        CsvRowValidationError(
                            lineNumber = record.startLineNumber,
                            reason = AccountMaskValidator.redactAccountRuns(outcome.reason),
                            rawRow = record.rawSummary,
                        ),
                    )
            }
        }
        return candidates to errors
    }

    private sealed interface ParseOutcome {
        data class Valid(
            val candidate: CsvParsedRowCandidate,
        ) : ParseOutcome

        data class Error(
            val reason: String,
        ) : ParseOutcome
    }

    @Suppress("ReturnCount")
    private fun parseRecord(
        record: QifRawRecord,
        dateOrder: CsvDateOrder,
        zoneId: ZoneId,
    ): ParseOutcome {
        val occurredAt =
            PassbookCsvImportEngine.parseDateToEpochMillis(
                rawValue = normalizeQifDate(record.dateRaw),
                zoneId = zoneId,
                dateOrder = dateOrder,
            ) ?: return ParseOutcome.Error(
                "Invalid or missing QIF date: '${AccountMaskValidator.redactAccountRuns(record.dateRaw).take(MAX_DATE_SNIPPET_CHARS)}'",
            )
        val currencyCode = FinancialTransaction.DEFAULT_CURRENCY_CODE
        val parsedAmount =
            PassbookCsvImportEngine.parseSignedAmountPaise(record.amountRaw, currencyCode)
                ?: return ParseOutcome.Error("Invalid or missing QIF amount")
        if (parsedAmount.absolutePaise <= 0L) {
            return ParseOutcome.Error("Amount must be greater than zero")
        }
        val rawMerchant = record.payeeRaw.ifBlank { record.memoRaw }.trim()
        if (rawMerchant.isEmpty()) {
            return ParseOutcome.Error("Missing merchant or description")
        }

        val merchantRedacted = AccountMaskValidator.redactAccountRuns(rawMerchant)
        val merchantNormalized =
            MerchantNormalizer.normalize(merchantRedacted).ifEmpty { merchantRedacted.lowercase(Locale.US) }
        val merchantDisplayName =
            AccountMaskValidator.redactAccountRuns(
                MerchantNormalizer.toDisplayTitle(merchantRedacted).ifEmpty { merchantRedacted },
            )
        val (categoryName, state) = resolveCategoryAndState(record.categoryRaw)
        val rrn = extractQifRrn(record.numberRaw)
        val last4 = AccountMaskValidator.requireMaskedLast4(record.maskedLast4)
        val accountId = PassbookCsvImportEngine.buildImportedAccountId(record.institution, record.accountKind, last4)

        return ParseOutcome.Valid(
            CsvParsedRowCandidate(
                lineNumber = record.startLineNumber,
                occurredAtEpochMillis = occurredAt,
                merchantRaw = merchantRedacted,
                merchantNormalized = merchantNormalized,
                merchantDisplayName = merchantDisplayName,
                amountPaise = parsedAmount.absolutePaise,
                direction = if (parsedAmount.isNegative) TransactionDirection.DEBIT else TransactionDirection.CREDIT,
                state = state,
                currencyCode = currencyCode,
                institution = record.institution,
                accountKind = record.accountKind,
                last4 = last4,
                accountId = accountId,
                paymentRail = resolveQifPaymentRail(record.accountKind),
                rrn = rrn,
                categoryName = categoryName,
                note = buildQifNote(record, rrn),
            ),
        )
    }

    private fun resolveCategoryAndState(rawCategory: String): Pair<String?, FinancialTransactionState> {
        val trimmed = rawCategory.trim()
        val isTransfer = trimmed.startsWith("[") && trimmed.endsWith("]")
        val categoryName =
            if (isTransfer) {
                trimmed
                    .removePrefix("[")
                    .removeSuffix("]")
                    .trim()
                    .takeIf { it.isNotEmpty() }
            } else {
                trimmed.takeIf { it.isNotEmpty() }
            }?.let(AccountMaskValidator::redactAccountRuns)
        val state =
            if (isTransfer) {
                FinancialTransactionState.INTERNAL_TRANSFER
            } else {
                FinancialTransactionState.POSTED_EXPENSE
            }
        return categoryName to state
    }

    private fun resolveQifPaymentRail(accountKind: AccountKind): PaymentRail =
        when (accountKind) {
            AccountKind.CREDIT_CARD -> PaymentRail.CARD
            AccountKind.WALLET -> PaymentRail.WALLET
            else -> PaymentRail.NEFT
        }

    private fun extractQifRrn(numberRaw: String): String? {
        val digitsOnly = numberRaw.trim().filter { it.isDigit() }
        return if (digitsOnly.length == RRN_DIGIT_LENGTH) digitsOnly else null
    }

    private fun buildQifNote(
        record: QifRawRecord,
        rrn: String?,
    ): String? {
        val noteParts =
            buildList {
                val memoClean = record.memoRaw.trim()
                if (memoClean.isNotEmpty() && !memoClean.equals(record.payeeRaw.trim(), ignoreCase = true)) {
                    add(AccountMaskValidator.redactAccountRuns(memoClean))
                }
                val numberClean = record.numberRaw.trim()
                if (numberClean.isNotEmpty() && rrn == null) {
                    add("Ref #${AccountMaskValidator.redactAccountRuns(numberClean)}")
                }
            }
        return noteParts.joinToString(" · ").takeIf { it.isNotEmpty() }
    }

    internal fun normalizeQifDate(rawDate: String): String {
        val trimmed = rawDate.trim()
        if (trimmed.isEmpty()) return ""
        val compact = SPACE_AROUND_SEP_REGEX.replace(trimmed, "$1")
        return compact.replace('\'', '/')
    }

    private fun mapQifAccountType(rawType: String): AccountKind {
        val lower = rawType.trim().lowercase(Locale.US)
        return when {
            lower == "ccard" || lower.contains("credit") || lower.contains("card") -> AccountKind.CREDIT_CARD
            lower == "cash" || lower.contains("wallet") -> AccountKind.WALLET
            else -> AccountKind.BANK_ACCOUNT
        }
    }
}
