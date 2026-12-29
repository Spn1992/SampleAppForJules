package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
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
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Result of streaming an OFX 1.x SGML, OFX 2.x XML, or QFX statement file.
 */
internal data class OfxParseResult(
    val totalTransactionBlocks: Int,
    val candidates: List<CsvParsedRowCandidate>,
    val errors: List<CsvRowValidationError>,
)

/**
 * Offline streaming parser for OFX 1.x SGML, OFX 2.x XML, and QFX bank/credit-card statements.
 *
 * Enforces the same 16 MiB input byte limit and 50,000-row cap as [Rfc4180StreamingCsvReader].
 * Raw `<ACCTID>` values are masked immediately via [AccountMaskValidator.requireMaskedLast4]
 * and `<FITID>` values are mapped to deterministic, account-scoped SHA-256 tokens stored in
 * [CsvParsedRowCandidate.rrn] for exact re-import deduplication without a Room migration.
 */
@Suppress("TooManyFunctions")
internal object OfxStatementParser {
    private const val DEFAULT_BUFFER_SIZE: Int = 8192
    private const val MAX_TAG_NAME_CHARS: Int = 64
    private const val MAX_FIELD_VALUE_CHARS: Int = 16_384
    private const val MAX_RAW_SUMMARY_CHARS: Int = 1_024
    private const val FITID_HASH_HEX_LENGTH: Int = 16
    private const val FITID_TOKEN_PREFIX: String = "ofx:"
    private const val MAX_ZONE_OFFSET_SECONDS: Int = 18 * 3600
    private const val SECONDS_PER_HOUR: Double = 3600.0
    private const val DATE_ONLY_LENGTH: Int = 8
    private const val DATE_HOUR_MIN_LENGTH: Int = 12
    private const val DATE_TIME_LENGTH: Int = 14
    private const val YEAR_END_INDEX: Int = 4
    private const val MONTH_END_INDEX: Int = 6
    private const val DAY_END_INDEX: Int = 8
    private const val HOUR_END_INDEX: Int = 10
    private const val MINUTE_END_INDEX: Int = 12
    private const val SECOND_END_INDEX: Int = 14
    private const val MAX_DATE_SNIPPET_CHARS: Int = 40

    private val OFX_DATE_REGEX =
        Regex("^(\\d{8,14})(?:\\.\\d+)?(?:\\[([+-]?\\d+(?:\\.\\d+|:\\d{2})?)(?::[^\\]]*)?\\]|(Z))?$", RegexOption.IGNORE_CASE)
    private val XML_ENTITY_REGEX = Regex("&(?:#(\\d+)|#x([0-9a-fA-F]+)|(amp|lt|gt|quot|apos));")
    private val CURRENCY_CODE_REGEX = Regex("^[A-Z]{3}$")

    private class StatementHeaderContext {
        var org: String = ""
        var bankId: String = ""
        var currencyCode: String = FinancialTransaction.DEFAULT_CURRENCY_CODE
        var maskedLast4: String = AccountMaskValidator.requireMaskedLast4("0000")
        var accountKind: AccountKind = AccountKind.BANK_ACCOUNT

        fun resetForStatementBlock(isCreditCardBlock: Boolean) {
            currencyCode = FinancialTransaction.DEFAULT_CURRENCY_CODE
            maskedLast4 = AccountMaskValidator.requireMaskedLast4("0000")
            accountKind = if (isCreditCardBlock) AccountKind.CREDIT_CARD else AccountKind.BANK_ACCOUNT
        }

        fun resolvedInstitution(): String {
            val raw = org.ifBlank { bankId }.ifBlank { PassbookCsvImportEngine.DEFAULT_IMPORTED_INSTITUTION }
            return AccountMaskValidator.redactAccountRuns(raw)
        }
    }

    private class MutableStmtTrn(
        val startLineNumber: Int,
    ) {
        var trnType: String = ""
        var dtPosted: String = ""
        var trnAmt: String = ""
        var fitId: String = ""
        var name: String = ""
        var memo: String = ""
        var checkNum: String = ""
        var curSym: String = ""

        fun rawSummary(): String {
            val parts =
                buildList {
                    if (trnType.isNotEmpty()) add("TRNTYPE=$trnType")
                    if (dtPosted.isNotEmpty()) add("DTPOSTED=$dtPosted")
                    if (trnAmt.isNotEmpty()) add("TRNAMT=$trnAmt")
                    if (name.isNotEmpty()) add("NAME=$name")
                    if (memo.isNotEmpty()) add("MEMO=$memo")
                    if (checkNum.isNotEmpty()) add("CHECKNUM=$checkNum")
                }
            return AccountMaskValidator.redactAccountRuns(parts.joinToString("; ").take(MAX_RAW_SUMMARY_CHARS))
        }
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod", "NestedBlockDepth")
    fun parse(
        inputStream: InputStream,
        zoneId: ZoneId = ZoneId.systemDefault(),
        maxRows: Int = Rfc4180StreamingCsvReader.MAX_ROWS,
        maxBytes: Long = Rfc4180StreamingCsvReader.MAX_TOTAL_INPUT_BYTES,
        maxTotalInputChars: Long = Rfc4180StreamingCsvReader.MAX_TOTAL_INPUT_CHARS,
    ): OfxParseResult {
        val bounded = Rfc4180StreamingCsvReader.boundedInputStream(inputStream = inputStream, maxBytes = maxBytes)
        val headerCtx = StatementHeaderContext()
        val candidates = ArrayList<CsvParsedRowCandidate>()
        val errors = ArrayList<CsvRowValidationError>()
        var totalBlocks = 0
        var activeTxn: MutableStmtTrn? = null
        var currentLeafTag: String? = null
        val textBuffer = StringBuilder()

        fun flushLeafText() {
            val tag = currentLeafTag ?: return
            currentLeafTag = null
            val rawValue = unescapeXmlEntities(textBuffer.toString().trim())
            textBuffer.setLength(0)
            if (rawValue.isEmpty()) return
            val txn = activeTxn
            if (txn != null) {
                applyTransactionField(txn, tag, rawValue)
            } else {
                applyHeaderField(headerCtx, tag, rawValue)
            }
        }

        fun finalizeTransaction(txn: MutableStmtTrn) {
            totalBlocks++
            if (totalBlocks > maxRows) {
                throw CsvInputLimitExceededException(
                    "OFX/QFX statement exceeds maximum transaction limit of $maxRows",
                )
            }
            when (val outcome = buildCandidate(txn, headerCtx, zoneId)) {
                is ParseOutcome.Valid -> candidates.add(outcome.candidate)
                is ParseOutcome.Error ->
                    errors.add(
                        CsvRowValidationError(
                            lineNumber = txn.startLineNumber,
                            reason = AccountMaskValidator.redactAccountRuns(outcome.reason),
                            rawRow = txn.rawSummary(),
                        ),
                    )
            }
        }

        BufferedReader(InputStreamReader(bounded, Charsets.UTF_8), DEFAULT_BUFFER_SIZE).use { reader ->
            var totalCharsRead = 0L
            var lineNumber = 1

            fun readChar(): Int {
                val ch = reader.read()
                if (ch != -1) {
                    totalCharsRead++
                    if (totalCharsRead > maxTotalInputChars) {
                        throw CsvInputLimitExceededException(
                            "OFX/QFX input exceeds maximum character limit of $maxTotalInputChars",
                        )
                    }
                    if (ch == '\n'.code) {
                        lineNumber++
                    }
                }
                return ch
            }

            var ch = readChar()
            while (ch != -1) {
                if (ch == '<'.code) {
                    flushLeafText()
                    val tagStartLine = lineNumber
                    val tagContent = StringBuilder()
                    ch = readChar()
                    while (ch != -1 && ch != '>'.code) {
                        if (tagContent.length < MAX_TAG_NAME_CHARS) {
                            tagContent.append(Char(ch))
                        }
                        ch = readChar()
                    }
                    val rawTag = tagContent.toString().trim()
                    if (rawTag.isNotEmpty() && !rawTag.startsWith("?") && !rawTag.startsWith("!")) {
                        val isClosing = rawTag.startsWith("/")
                        val isSelfClosing = rawTag.endsWith("/")
                        val tagName =
                            rawTag
                                .removePrefix("/")
                                .removeSuffix("/")
                                .substringBefore(' ')
                                .substringBefore('\t')
                                .trim()
                                .uppercase(Locale.US)
                        if (isClosing) {
                            if (tagName == "STMTTRN") {
                                activeTxn?.let { txn ->
                                    activeTxn = null
                                    finalizeTransaction(txn)
                                }
                            }
                            currentLeafTag = null
                        } else if (!isSelfClosing) {
                            when (tagName) {
                                "STMTRS" -> headerCtx.resetForStatementBlock(isCreditCardBlock = false)
                                "CCSTMTRS" -> headerCtx.resetForStatementBlock(isCreditCardBlock = true)
                                "CCACCTFROM" -> headerCtx.accountKind = AccountKind.CREDIT_CARD
                                "STMTTRN" -> {
                                    activeTxn?.let { previous ->
                                        finalizeTransaction(previous)
                                    }
                                    activeTxn = MutableStmtTrn(startLineNumber = tagStartLine)
                                    currentLeafTag = null
                                }
                                else -> {
                                    currentLeafTag = tagName
                                    textBuffer.setLength(0)
                                }
                            }
                        }
                    }
                } else if (currentLeafTag != null) {
                    if (textBuffer.length < MAX_FIELD_VALUE_CHARS) {
                        textBuffer.append(Char(ch))
                    }
                }
                ch = readChar()
            }
        }

        flushLeafText()
        activeTxn?.let { dangling ->
            finalizeTransaction(dangling)
        }

        return OfxParseResult(
            totalTransactionBlocks = totalBlocks,
            candidates = candidates,
            errors = errors,
        )
    }

    private fun applyHeaderField(
        headerCtx: StatementHeaderContext,
        tag: String,
        value: String,
    ) {
        when (tag) {
            "ORG" -> headerCtx.org = AccountMaskValidator.redactAccountRuns(value)
            "BANKID" -> if (headerCtx.bankId.isEmpty()) headerCtx.bankId = AccountMaskValidator.redactAccountRuns(value)
            "CURDEF" -> {
                val upper = value.uppercase(Locale.US)
                if (CURRENCY_CODE_REGEX.matches(upper)) {
                    headerCtx.currencyCode = InrCurrencyFormatter.normalizeCurrencyCode(upper)
                }
            }
            "ACCTID" -> {
                // Mask raw ACCTID immediately; never retain the full account number.
                headerCtx.maskedLast4 = PassbookCsvImportEngine.extractSafeLast4OrUnknown(value)
            }
            "ACCTTYPE" -> {
                headerCtx.accountKind = mapOfxAccountType(value, headerCtx.accountKind)
            }
        }
    }

    private fun applyTransactionField(
        txn: MutableStmtTrn,
        tag: String,
        value: String,
    ) {
        when (tag) {
            "TRNTYPE" -> txn.trnType = value.uppercase(Locale.US)
            "DTPOSTED" -> txn.dtPosted = value
            "TRNAMT" -> txn.trnAmt = value
            "FITID" -> txn.fitId = value
            "NAME" -> txn.name = value
            "MEMO" -> txn.memo = value
            "CHECKNUM" -> txn.checkNum = value
            "CURSYM" -> txn.curSym = value.uppercase(Locale.US)
        }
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
    private fun buildCandidate(
        txn: MutableStmtTrn,
        headerCtx: StatementHeaderContext,
        zoneId: ZoneId,
    ): ParseOutcome {
        val occurredAt =
            parseOfxDateToEpochMillis(txn.dtPosted, zoneId)
                ?: return ParseOutcome.Error(
                    "Invalid or missing OFX date: '${AccountMaskValidator.redactAccountRuns(txn.dtPosted).take(MAX_DATE_SNIPPET_CHARS)}'",
                )
        val currencyCode = resolveOfxCurrency(txn.curSym, headerCtx.currencyCode)
        val parsedAmt =
            PassbookCsvImportEngine.parseSignedAmountPaise(txn.trnAmt, currencyCode)
                ?: return ParseOutcome.Error("Invalid or missing OFX amount")
        if (parsedAmt.absolutePaise <= 0L) {
            return ParseOutcome.Error("Amount must be greater than zero")
        }
        val rawMerchant = txn.name.ifBlank { txn.memo }.trim()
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
        val institution = headerCtx.resolvedInstitution()
        val accountKind = headerCtx.accountKind
        val last4 = AccountMaskValidator.requireMaskedLast4(headerCtx.maskedLast4)
        val accountId = PassbookCsvImportEngine.buildImportedAccountId(institution, accountKind, last4)

        return ParseOutcome.Valid(
            CsvParsedRowCandidate(
                lineNumber = txn.startLineNumber,
                occurredAtEpochMillis = occurredAt,
                merchantRaw = merchantRedacted,
                merchantNormalized = merchantNormalized,
                merchantDisplayName = merchantDisplayName,
                amountPaise = parsedAmt.absolutePaise,
                direction = resolveOfxDirection(parsedAmt, txn.trnType),
                state = resolveOfxState(txn.trnType),
                currencyCode = currencyCode,
                institution = institution,
                accountKind = accountKind,
                last4 = last4,
                accountId = accountId,
                paymentRail = mapOfxPaymentRail(txn.trnType, accountKind),
                rrn = resolveScopedFitId(accountId, txn.fitId),
                note = buildOfxNote(txn),
            ),
        )
    }

    private fun resolveOfxCurrency(
        curSym: String,
        headerCurrencyCode: String,
    ): String =
        if (CURRENCY_CODE_REGEX.matches(curSym)) {
            InrCurrencyFormatter.normalizeCurrencyCode(curSym)
        } else {
            headerCurrencyCode
        }

    private fun resolveOfxDirection(
        parsedAmt: PassbookCsvImportEngine.ParsedAmount,
        trnType: String,
    ): TransactionDirection =
        when {
            parsedAmt.isNegative -> TransactionDirection.DEBIT
            !parsedAmt.hasExplicitSign && trnType == "DEBIT" -> TransactionDirection.DEBIT
            else -> TransactionDirection.CREDIT
        }

    private fun resolveOfxState(trnType: String): FinancialTransactionState =
        if (trnType == "XFER") {
            FinancialTransactionState.INTERNAL_TRANSFER
        } else {
            FinancialTransactionState.POSTED_EXPENSE
        }

    private fun resolveScopedFitId(
        accountId: String,
        rawFitId: String,
    ): String? =
        rawFitId
            .trim()
            .takeIf { it.isNotEmpty() }
            ?.let { fitId -> buildScopedFitIdToken(accountId = accountId, rawFitId = fitId) }

    private fun buildOfxNote(txn: MutableStmtTrn): String? {
        val noteParts =
            buildList {
                val memoClean = txn.memo.trim()
                if (memoClean.isNotEmpty() && !memoClean.equals(txn.name.trim(), ignoreCase = true)) {
                    add(AccountMaskValidator.redactAccountRuns(memoClean))
                }
                val checkClean = txn.checkNum.trim()
                if (checkClean.isNotEmpty()) {
                    add("Check #${AccountMaskValidator.redactAccountRuns(checkClean)}")
                }
            }
        return noteParts.joinToString(" · ").takeIf { it.isNotEmpty() }
    }

    internal fun buildScopedFitIdToken(
        accountId: String,
        rawFitId: String,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hashBytes = digest.digest("$accountId|${rawFitId.trim()}".toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(FITID_HASH_HEX_LENGTH)
        for (byte in hashBytes) {
            if (hex.length >= FITID_HASH_HEX_LENGTH) break
            val unsigned = byte.toInt() and 0xFF
            hex.append(HEX_CHARS[unsigned ushr 4])
            hex.append(HEX_CHARS[unsigned and 0x0F])
        }
        return "$FITID_TOKEN_PREFIX$hex"
    }

    @Suppress("ReturnCount")
    internal fun parseOfxDateToEpochMillis(
        rawValue: String,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        val match = OFX_DATE_REGEX.matchEntire(rawValue.trim()) ?: return null
        val digits = match.groupValues[1]
        val date = parseOfxLocalDate(digits) ?: return null
        val zone = resolveOfxZone(match.groupValues[2], match.groupValues[3], zoneId) ?: return null
        if (digits.length == DATE_ONLY_LENGTH) {
            return date.atStartOfDay(zone).toInstant().toEpochMilli()
        }
        return parseOfxTimeToEpochMillis(date, digits, zone)
    }

    private fun parseOfxLocalDate(digits: String): LocalDate? {
        val year = digits.substring(0, YEAR_END_INDEX).toIntOrNull() ?: return null
        val month = digits.substring(YEAR_END_INDEX, MONTH_END_INDEX).toIntOrNull() ?: return null
        val day = digits.substring(MONTH_END_INDEX, DAY_END_INDEX).toIntOrNull() ?: return null
        return try {
            LocalDate.of(year, month, day)
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveOfxZone(
        offsetSpec: String,
        utcMarker: String,
        defaultZoneId: ZoneId,
    ): ZoneId? =
        when {
            utcMarker.equals("Z", ignoreCase = true) -> ZoneOffset.UTC
            offsetSpec.isNotEmpty() -> parseOfxZoneOffset(offsetSpec)
            else -> defaultZoneId
        }

    @Suppress("ReturnCount")
    private fun parseOfxTimeToEpochMillis(
        date: LocalDate,
        digits: String,
        zone: ZoneId,
    ): Long? {
        if (digits.length < DATE_HOUR_MIN_LENGTH) return null
        val hour = digits.substring(DAY_END_INDEX, HOUR_END_INDEX).toIntOrNull() ?: return null
        val minute = digits.substring(HOUR_END_INDEX, MINUTE_END_INDEX).toIntOrNull() ?: return null
        val second =
            if (digits.length >= DATE_TIME_LENGTH) {
                digits.substring(MINUTE_END_INDEX, SECOND_END_INDEX).toIntOrNull() ?: return null
            } else {
                0
            }
        return try {
            LocalDateTime
                .of(date.year, date.monthValue, date.dayOfMonth, hour, minute, second)
                .atZone(zone)
                .toInstant()
                .toEpochMilli()
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("ReturnCount")
    private fun parseOfxZoneOffset(offsetSpec: String): ZoneOffset? {
        val trimmed = offsetSpec.trim()
        if (trimmed.contains(':')) {
            val normalized =
                if (trimmed.startsWith("+") || trimmed.startsWith("-")) trimmed else "+$trimmed"
            return try {
                ZoneOffset.of(normalized)
            } catch (_: Exception) {
                null
            }
        }
        val hours = trimmed.toDoubleOrNull() ?: return null
        val totalSeconds = (hours * SECONDS_PER_HOUR).roundToInt()
        if (totalSeconds !in -MAX_ZONE_OFFSET_SECONDS..MAX_ZONE_OFFSET_SECONDS) return null
        return try {
            ZoneOffset.ofTotalSeconds(totalSeconds)
        } catch (_: Exception) {
            null
        }
    }

    private fun mapOfxAccountType(
        rawType: String,
        fallback: AccountKind,
    ): AccountKind {
        val upper = rawType.trim().uppercase(Locale.US)
        return when {
            upper.contains("CREDITCARD") || upper == "CREDIT_CARD" || upper == "CC" -> AccountKind.CREDIT_CARD
            upper == "CHECKING" || upper == "SAVINGS" || upper == "MONEYMRKT" || upper == "CREDITLINE" ->
                AccountKind.BANK_ACCOUNT
            else -> fallback
        }
    }

    private fun mapOfxPaymentRail(
        trnType: String,
        accountKind: AccountKind,
    ): PaymentRail =
        when {
            accountKind == AccountKind.CREDIT_CARD -> PaymentRail.CARD
            trnType == "POS" || trnType == "ATM" -> PaymentRail.CARD
            else -> PaymentRail.NEFT
        }

    internal fun unescapeXmlEntities(input: String): String {
        if (!input.contains('&')) return input
        return XML_ENTITY_REGEX.replace(input) { match ->
            val decimal = match.groupValues[1]
            val hex = match.groupValues[2]
            val named = match.groupValues[3]
            when {
                decimal.isNotEmpty() ->
                    decimal
                        .toIntOrNull()
                        ?.takeIf { it in Char.MIN_VALUE.code..Char.MAX_VALUE.code }
                        ?.let { Char(it).toString() }
                        ?: match.value
                hex.isNotEmpty() ->
                    hex
                        .toIntOrNull(16)
                        ?.takeIf { it in Char.MIN_VALUE.code..Char.MAX_VALUE.code }
                        ?.let { Char(it).toString() }
                        ?: match.value
                named == "amp" -> "&"
                named == "lt" -> "<"
                named == "gt" -> ">"
                named == "quot" -> "\""
                named == "apos" -> "'"
                else -> match.value
            }
        }
    }

    private val HEX_CHARS: CharArray = "0123456789abcdef".toCharArray()
}
