@file:Suppress("LargeClass", "LongMethod", "CyclomaticComplexMethod")

package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.CsvSanitizer
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.common.MerchantNormalizer
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.SequenceInputStream
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlin.math.abs

/**
 * Offline CSV import engine handling preset detection, flexible date & amount parsing,
 * account number masking/redaction, duplicate detection, starter template generation,
 * and sanitized per-row error report export.
 */
@Suppress("TooManyFunctions")
object PassbookCsvImportEngine {
    const val ERROR_REPORT_HEADER: String = "line_number,error_reason,raw_row"
    private const val UNKNOWN_LAST4: String = "0000"
    internal const val DEFAULT_IMPORTED_INSTITUTION: String = "Imported Statement"
    private const val DUPLICATE_TIME_WINDOW_MILLIS: Long = 24L * 60L * 60L * 1000L
    private const val SAMPLE_PREVIEW_ROW_LIMIT: Int = 5
    private const val FORMAT_SNIFF_BUFFER_BYTES: Int = 4096
    private const val UTF8_BOM_CHAR: Char = '\uFEFF'
    private val PASSBOOK_HEADER_COLUMNS: List<String> =
        PassbookCsvExporter.CSV_HEADER.split(",").map { it.trim().lowercase(Locale.US) }

    private val NUMBERED_PREFIX_REGEX = Regex("^\\(\\d+\\)\\s*")
    private val CAMEL_CASE_BOUNDARY_REGEX = Regex("([a-z0-9])([A-Z])")
    private val NON_ALPHANUM_REGEX = Regex("[^a-z0-9]+")
    private val NON_ALPHANUM_SLUG_REGEX = Regex("[^a-z0-9]+")
    private val CURRENCY_SYMBOL_PREFIX_REGEX =
        Regex(
            "^(?:rs\\.?|nt\\$|inr|usd|eur|gbp|aed|sgd|aud|cad|jpy|krw|vnd|clp|isk|huf|twd|₹|\\$|€|£|¥|₩|₫)\\s*",
            RegexOption.IGNORE_CASE,
        )
    private val CURRENCY_CODE_REGEX = Regex("^[A-Z]{3}$")
    private val LEADING_CSV_NEUTRALIZE_QUOTE = Regex("^'(?=[=+\\-@\\t\\r])")
    private val NUMERIC_SLASH_OR_DASH_DATE_REGEX =
        Regex("^(\\d{1,2})([/-])(\\d{1,2})\\2(\\d{2}|\\d{4})(?:\\s+.*)?$")
    private val DEBIT_HEADER_TOKENS = setOf("debit", "dr", "withdrawal")
    private val CREDIT_HEADER_TOKENS = setOf("credit", "cr", "deposit")

    private val UNAMBIGUOUS_DATE_TIME_FORMATTERS: List<DateTimeFormatter> =
        listOf(
            DateTimeFormatter.ISO_LOCAL_DATE_TIME,
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US),
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US),
            DateTimeFormatterBuilder()
                .parseCaseInsensitive()
                .appendPattern("dd MMM yyyy HH:mm:ss")
                .toFormatter(Locale.US),
            DateTimeFormatterBuilder()
                .parseCaseInsensitive()
                .appendPattern("dd-MMM-yyyy HH:mm:ss")
                .toFormatter(Locale.US),
        )

    private val DMY_DATE_TIME_FORMATTERS: List<DateTimeFormatter> =
        listOf(
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss", Locale.US),
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm", Locale.US),
            DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm:ss", Locale.US),
            DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm", Locale.US),
        )

    private val MDY_DATE_TIME_FORMATTERS: List<DateTimeFormatter> =
        listOf(
            DateTimeFormatter.ofPattern("MM/dd/yyyy HH:mm:ss", Locale.US),
            DateTimeFormatter.ofPattern("MM/dd/yyyy HH:mm", Locale.US),
            DateTimeFormatter.ofPattern("MM-dd-yyyy HH:mm:ss", Locale.US),
            DateTimeFormatter.ofPattern("MM-dd-yyyy HH:mm", Locale.US),
        )

    private val UNAMBIGUOUS_DATE_FORMATTERS: List<DateTimeFormatter> =
        listOf(
            DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.ofPattern("yyyy/MM/dd", Locale.US),
            DateTimeFormatterBuilder()
                .parseCaseInsensitive()
                .appendPattern("dd MMM yyyy")
                .toFormatter(Locale.US),
            DateTimeFormatterBuilder()
                .parseCaseInsensitive()
                .appendPattern("d MMM yyyy")
                .toFormatter(Locale.US),
            DateTimeFormatterBuilder()
                .parseCaseInsensitive()
                .appendPattern("dd-MMM-yyyy")
                .toFormatter(Locale.US),
            DateTimeFormatterBuilder()
                .parseCaseInsensitive()
                .appendPattern("d-MMM-yyyy")
                .toFormatter(Locale.US),
            DateTimeFormatterBuilder()
                .parseCaseInsensitive()
                .appendPattern("MMM dd, yyyy")
                .toFormatter(Locale.US),
        )

    private val DMY_DATE_FORMATTERS: List<DateTimeFormatter> =
        listOf(
            DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.US),
            DateTimeFormatter.ofPattern("d/M/yyyy", Locale.US),
            DateTimeFormatter.ofPattern("dd-MM-yyyy", Locale.US),
            DateTimeFormatter.ofPattern("d-M-yyyy", Locale.US),
            DateTimeFormatter.ofPattern("dd/MM/yy", Locale.US),
            DateTimeFormatter.ofPattern("d/M/yy", Locale.US),
            DateTimeFormatter.ofPattern("dd-MM-yy", Locale.US),
            DateTimeFormatter.ofPattern("d-M-yy", Locale.US),
        )

    private val MDY_DATE_FORMATTERS: List<DateTimeFormatter> =
        listOf(
            DateTimeFormatter.ofPattern("MM/dd/yyyy", Locale.US),
            DateTimeFormatter.ofPattern("M/d/yyyy", Locale.US),
            DateTimeFormatter.ofPattern("MM-dd-yyyy", Locale.US),
            DateTimeFormatter.ofPattern("M-d-yyyy", Locale.US),
            DateTimeFormatter.ofPattern("MM/dd/yy", Locale.US),
            DateTimeFormatter.ofPattern("M/d/yy", Locale.US),
            DateTimeFormatter.ofPattern("MM-dd-yy", Locale.US),
            DateTimeFormatter.ofPattern("M-d-yy", Locale.US),
        )

    enum class StatementImportFormat {
        CSV,
        OFX_QFX,
        QIF,
    }

    internal data class LoadedStatementImport(
        val format: StatementImportFormat,
        val csvRecords: List<CsvStreamRecord> = emptyList(),
        val qifRecords: List<QifRawRecord> = emptyList(),
        val preview: CsvImportDryRunPreview? = null,
    )

    fun sniffStatementFormat(
        fileName: String,
        leadingBytes: ByteArray,
        length: Int = leadingBytes.size,
    ): StatementImportFormat {
        val safeLen = length.coerceIn(0, leadingBytes.size)
        val prefix =
            if (safeLen > 0) {
                String(leadingBytes, 0, safeLen, Charsets.UTF_8)
                    .removePrefix(UTF8_BOM_CHAR.toString())
                    .trimStart()
            } else {
                ""
            }
        val upperPrefix = prefix.uppercase(Locale.US)
        val firstNonBlankLine =
            upperPrefix
                .lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() }
                .orEmpty()

        val hasOfxSignature =
            upperPrefix.startsWith("OFXHEADER:") ||
                upperPrefix.contains("<?OFX") ||
                upperPrefix.contains("<OFX>") ||
                upperPrefix.contains("<OFX ") ||
                upperPrefix.contains("<STMTTRN>") ||
                upperPrefix.contains("<BANKMSGSRSV1>") ||
                upperPrefix.contains("<CREDITCARDMSGSRSV1>")
        if (hasOfxSignature) {
            return StatementImportFormat.OFX_QFX
        }

        val hasQifSignature =
            firstNonBlankLine.startsWith("!TYPE:") ||
                firstNonBlankLine.startsWith("!ACCOUNT") ||
                firstNonBlankLine.startsWith("!OPTION:") ||
                firstNonBlankLine.startsWith("!CLEAR:")
        if (hasQifSignature) {
            return StatementImportFormat.QIF
        }

        val lowerExt = fileName.trim().substringAfterLast('.', "").lowercase(Locale.US)
        return when (lowerExt) {
            "ofx", "qfx" -> StatementImportFormat.OFX_QFX
            "qif" -> StatementImportFormat.QIF
            else -> StatementImportFormat.CSV
        }
    }

    internal data class StatementImportLimits(
        val maxRows: Int = Rfc4180StreamingCsvReader.MAX_ROWS,
        val maxBytes: Long = Rfc4180StreamingCsvReader.MAX_TOTAL_INPUT_BYTES,
    )

    internal fun parseAndBuildDryRunPreview(
        fileName: String,
        inputStream: InputStream,
        existingIndex: DuplicateLookupIndex,
        zoneId: ZoneId = ZoneId.systemDefault(),
        limits: StatementImportLimits = StatementImportLimits(),
    ): LoadedStatementImport {
        val maxRows = limits.maxRows
        val maxBytes = limits.maxBytes
        val bounded = Rfc4180StreamingCsvReader.boundedInputStream(inputStream = inputStream, maxBytes = maxBytes)
        val sniffBuffer = ByteArray(FORMAT_SNIFF_BUFFER_BYTES)
        var sniffRead = 0
        while (sniffRead < sniffBuffer.size) {
            val count = bounded.read(sniffBuffer, sniffRead, sniffBuffer.size - sniffRead)
            if (count <= 0) break
            sniffRead += count
        }
        val format = sniffStatementFormat(fileName = fileName, leadingBytes = sniffBuffer, length = sniffRead)
        val replayStream: InputStream =
            SequenceInputStream(
                ByteArrayInputStream(sniffBuffer, 0, sniffRead),
                bounded,
            )

        return when (format) {
            StatementImportFormat.CSV -> {
                val parsedRecords =
                    Rfc4180StreamingCsvReader.readAll(
                        inputStream = replayStream,
                        maxRows = maxRows,
                        maxBytes = maxBytes,
                    )
                val preview =
                    if (parsedRecords.size <= 1) {
                        null
                    } else {
                        buildDryRunPreview(
                            fileName = fileName,
                            records = parsedRecords,
                            existingIndex = existingIndex,
                            zoneId = zoneId,
                        )
                    }
                LoadedStatementImport(
                    format = format,
                    csvRecords = parsedRecords,
                    preview = preview,
                )
            }
            StatementImportFormat.OFX_QFX -> {
                val parsed =
                    OfxStatementParser.parse(
                        inputStream = replayStream,
                        zoneId = zoneId,
                        maxRows = maxRows,
                        maxBytes = maxBytes,
                    )
                val preview =
                    if (parsed.totalTransactionBlocks == 0) {
                        null
                    } else {
                        buildOfxDryRunPreview(
                            fileName = fileName,
                            parseResult = parsed,
                            existingIndex = existingIndex,
                            zoneId = zoneId,
                        )
                    }
                LoadedStatementImport(
                    format = format,
                    preview = preview,
                )
            }
            StatementImportFormat.QIF -> {
                val qifRecords =
                    QifStatementParser.readRawRecords(
                        inputStream = replayStream,
                        maxRows = maxRows,
                        maxBytes = maxBytes,
                    )
                val preview =
                    if (qifRecords.isEmpty()) {
                        null
                    } else {
                        buildQifDryRunPreview(
                            fileName = fileName,
                            qifRecords = qifRecords,
                            existingIndex = existingIndex,
                            dateOrderOverride = CsvDateOrder.AUTO,
                            zoneId = zoneId,
                        )
                    }
                LoadedStatementImport(
                    format = format,
                    qifRecords = qifRecords,
                    preview = preview,
                )
            }
        }
    }

    internal fun buildOfxDryRunPreview(
        fileName: String,
        parseResult: OfxParseResult,
        existingIndex: DuplicateLookupIndex,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): CsvImportDryRunPreview {
        val safeFileName = AccountMaskValidator.redactAccountRuns(fileName.trim().ifEmpty { "statement.ofx" })
        val annotated = annotateCandidatesWithDuplicates(parseResult.candidates, existingIndex, zoneId)
        return CsvImportDryRunPreview(
            fileName = safeFileName,
            detectedPreset = CsvImportSourcePreset.OFX_QFX,
            headers = emptyList(),
            sampleRows = emptyList(),
            mapping = CsvColumnMapping(),
            totalDataRows = parseResult.totalTransactionBlocks,
            candidates = annotated,
            errors = parseResult.errors,
            hasAmbiguousDates = false,
        )
    }

    internal fun buildQifDryRunPreview(
        fileName: String,
        qifRecords: List<QifRawRecord>,
        existingIndex: DuplicateLookupIndex,
        dateOrderOverride: CsvDateOrder = CsvDateOrder.AUTO,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): CsvImportDryRunPreview {
        val safeFileName = AccountMaskValidator.redactAccountRuns(fileName.trim().ifEmpty { "statement.qif" })
        val inference = QifStatementParser.inferDateOrder(qifRecords)
        val effectiveDateOrder =
            when (dateOrderOverride) {
                CsvDateOrder.AUTO -> inference.inferredOrder
                CsvDateOrder.DMY, CsvDateOrder.MDY -> dateOrderOverride
            }
        val (rawCandidates, errors) =
            QifStatementParser.buildCandidatesAndErrors(
                records = qifRecords,
                dateOrder = effectiveDateOrder,
                zoneId = zoneId,
            )
        val annotated = annotateCandidatesWithDuplicates(rawCandidates, existingIndex, zoneId)
        return CsvImportDryRunPreview(
            fileName = safeFileName,
            detectedPreset = CsvImportSourcePreset.QIF,
            headers = emptyList(),
            sampleRows = emptyList(),
            mapping = CsvColumnMapping(dateOrder = dateOrderOverride),
            totalDataRows = qifRecords.size,
            candidates = annotated,
            errors = errors,
            hasAmbiguousDates = inference.isAmbiguous,
        )
    }

    private fun annotateCandidatesWithDuplicates(
        rawCandidates: List<CsvParsedRowCandidate>,
        existingIndex: DuplicateLookupIndex,
        zoneId: ZoneId,
    ): List<CsvParsedRowCandidate> {
        val intraFileIndex = DuplicateLookupIndex()
        val annotatedList = ArrayList<CsvParsedRowCandidate>(rawCandidates.size)
        for (candidate in rawCandidates) {
            val candidateFp = DuplicateFingerprint.fromCandidate(candidate, zoneId)
            val duplicateMatch =
                detectDuplicate(
                    candidateFp = candidateFp,
                    existingIndex = existingIndex,
                    intraFileIndex = intraFileIndex,
                )
            val annotated =
                if (duplicateMatch != null) {
                    candidate.copy(
                        duplicateReason = duplicateMatch.first,
                        includeInImport = false,
                    )
                } else {
                    candidate.copy(includeInImport = true)
                }
            annotatedList.add(annotated)
            intraFileIndex.add(candidateFp)
        }
        return annotatedList
    }

    fun detectPresetAndMapping(headers: List<String>): Pair<CsvImportSourcePreset, CsvColumnMapping> {
        val normalized = headers.map(::normalizeHeader)
        if (isPassbookHeader(normalized)) {
            return CsvImportSourcePreset.PASSBOOK_EXPORT to passbookColumnMapping()
        }
        if (isBluecoinsAdvancedHeader(normalized)) {
            return CsvImportSourcePreset.BLUECOINS_ADVANCED to bluecoinsAdvancedMapping(normalized)
        }
        if (isBluecoinsStandardHeader(normalized)) {
            return CsvImportSourcePreset.BLUECOINS_STANDARD to bluecoinsStandardMapping(normalized)
        }
        return CsvImportSourcePreset.CUSTOM_CSV to inferCustomColumnMapping(normalized)
    }

    fun buildDryRunPreview(
        fileName: String,
        records: List<CsvStreamRecord>,
        existingTransactions: List<FinancialTransaction>,
        mappingOverride: CsvColumnMapping? = null,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): CsvImportDryRunPreview =
        buildDryRunPreview(
            fileName = fileName,
            records = records,
            existingIndex = DuplicateLookupIndex.fromTransactions(existingTransactions, zoneId),
            mappingOverride = mappingOverride,
            zoneId = zoneId,
        )

    @Suppress("LongMethod")
    fun buildDryRunPreview(
        fileName: String,
        records: List<CsvStreamRecord>,
        existingIndex: DuplicateLookupIndex,
        mappingOverride: CsvColumnMapping? = null,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): CsvImportDryRunPreview {
        val safeFileName = AccountMaskValidator.redactAccountRuns(fileName.trim().ifEmpty { "statement.csv" })
        if (records.isEmpty()) {
            return CsvImportDryRunPreview(
                fileName = safeFileName,
                detectedPreset = CsvImportSourcePreset.CUSTOM_CSV,
                headers = emptyList(),
                sampleRows = emptyList(),
                mapping = mappingOverride ?: CsvColumnMapping(),
                totalDataRows = 0,
                candidates = emptyList(),
                errors = emptyList(),
            )
        }
        val headerRecord = records.first()
        val rawHeaders = headerRecord.fields.map { it.trim() }
        val (detectedPreset, detectedMapping) = detectPresetAndMapping(rawHeaders)
        val headers = rawHeaders.map { AccountMaskValidator.redactAccountRuns(it) }
        val activeMapping = mappingOverride ?: detectedMapping
        val dataRecords = records.drop(1)
        val sampleRows =
            dataRecords.take(SAMPLE_PREVIEW_ROW_LIMIT).map { row ->
                row.fields.map { AccountMaskValidator.redactAccountRuns(it) }
            }
        val effectiveDateOrder =
            when (activeMapping.dateOrder) {
                CsvDateOrder.AUTO -> inferDateOrder(dataRecords, activeMapping.dateColumnIndex)
                CsvDateOrder.DMY, CsvDateOrder.MDY -> activeMapping.dateOrder
            }

        val intraFileIndex = DuplicateLookupIndex()
        val candidates = ArrayList<CsvParsedRowCandidate>(dataRecords.size)
        val errors = ArrayList<CsvRowValidationError>()

        for (record in dataRecords) {
            when (val parsed = parseRow(record, activeMapping, detectedPreset, zoneId, effectiveDateOrder)) {
                is RowParseOutcome.Valid -> {
                    val candidate = parsed.candidate
                    val candidateFp = DuplicateFingerprint.fromCandidate(candidate, zoneId)
                    val duplicateMatch =
                        detectDuplicate(
                            candidateFp = candidateFp,
                            existingIndex = existingIndex,
                            intraFileIndex = intraFileIndex,
                        )
                    val annotated =
                        if (duplicateMatch != null) {
                            candidate.copy(
                                duplicateReason = duplicateMatch.first,
                                includeInImport = false,
                            )
                        } else {
                            candidate.copy(includeInImport = true)
                        }
                    candidates.add(annotated)
                    intraFileIndex.add(candidateFp)
                }
                is RowParseOutcome.Error -> {
                    errors.add(
                        CsvRowValidationError(
                            lineNumber = record.lineNumber,
                            reason = AccountMaskValidator.redactAccountRuns(parsed.reason),
                            rawRow = AccountMaskValidator.redactAccountRuns(record.rawRecord),
                        ),
                    )
                }
            }
        }

        return CsvImportDryRunPreview(
            fileName = safeFileName,
            detectedPreset = detectedPreset,
            headers = headers,
            sampleRows = sampleRows,
            mapping = activeMapping,
            totalDataRows = dataRecords.size,
            candidates = candidates,
            errors = errors,
        )
    }

    fun writeStarterTemplateToStream(outputStream: OutputStream): Int {
        val sampleRows =
            listOf(
                listOf(
                    "2026-12-01T09:30:00Z",
                    "Swiggy",
                    "Food & Dining",
                    "DEBIT",
                    "INR",
                    "450.00",
                    "0.00",
                    "450.00",
                    "HDFC Bank",
                    "BANK_ACCOUNT",
                    "····1234",
                    "UPI",
                    "POSTED_EXPENSE",
                    "633512345678",
                    "lunch|weekday",
                    "Sample expense row - replace with your transactions",
                ),
                listOf(
                    "2026-12-02T11:00:00Z",
                    "Acme Corp Payroll",
                    "Other",
                    "CREDIT",
                    "INR",
                    "85000.00",
                    "0.00",
                    "0.00",
                    "HDFC Bank",
                    "BANK_ACCOUNT",
                    "····1234",
                    "NEFT",
                    "POSTED_EXPENSE",
                    "",
                    "salary",
                    "Sample credit row",
                ),
            )
        outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write(PassbookCsvExporter.CSV_HEADER)
            writer.write("\r\n")
            for (row in sampleRows) {
                writer.write(CsvSanitizer.escapeCsvRow(row))
                writer.write("\r\n")
            }
            writer.flush()
        }
        return sampleRows.size
    }

    fun writeErrorReportToStream(
        errors: List<CsvRowValidationError>,
        outputStream: OutputStream,
    ): Int {
        outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write(ERROR_REPORT_HEADER)
            writer.write("\r\n")
            for (error in errors) {
                writer.write(
                    CsvSanitizer.escapeCsvRow(
                        error.lineNumber.toString(),
                        AccountMaskValidator.redactAccountRuns(error.reason),
                        AccountMaskValidator.redactAccountRuns(error.rawRow),
                    ),
                )
                writer.write("\r\n")
            }
            writer.flush()
        }
        return errors.size
    }

    internal fun buildImportedAccountId(
        institution: String,
        accountKind: AccountKind,
        last4: String,
    ): String {
        val safeLast4 = AccountMaskValidator.requireMaskedLast4(last4)
        val kindPrefix =
            when (accountKind) {
                AccountKind.BANK_ACCOUNT -> "bank_account_"
                AccountKind.CREDIT_CARD -> "credit_card_"
                AccountKind.RUPAY_CREDIT_CARD -> "rupay_credit_card_"
                AccountKind.WALLET -> "wallet_"
            }
        val slug =
            institution
                .trim()
                .lowercase(Locale.US)
                .replace(NON_ALPHANUM_SLUG_REGEX, "_")
                .trim('_')
                .ifEmpty { "imported" }
        return "$kindPrefix${slug}_$safeLast4"
    }

    internal fun inferDateOrder(
        dataRecords: List<CsvStreamRecord>,
        dateColumnIndex: Int?,
    ): CsvDateOrder {
        if (dateColumnIndex == null) return CsvDateOrder.DMY
        var dmyEvidence = 0
        var mdyEvidence = 0
        for (record in dataRecords) {
            val raw = stripCsvFormulaQuote(fieldAt(record.fields, dateColumnIndex)).trim()
            val match = NUMERIC_SLASH_OR_DASH_DATE_REGEX.matchEntire(raw) ?: continue
            val first = match.groupValues[1].toIntOrNull() ?: continue
            val second = match.groupValues[3].toIntOrNull() ?: continue
            if (first > 12 && second in 1..12) {
                dmyEvidence++
            } else if (second > 12 && first in 1..12) {
                mdyEvidence++
            }
        }
        return if (mdyEvidence > dmyEvidence) CsvDateOrder.MDY else CsvDateOrder.DMY
    }

    internal fun parseDateToEpochMillis(
        rawValue: String,
        zoneId: ZoneId = ZoneId.systemDefault(),
        dateOrder: CsvDateOrder = CsvDateOrder.DMY,
    ): Long? {
        val cleaned = stripCsvFormulaQuote(rawValue).trim()
        if (cleaned.isEmpty()) return null
        try {
            return Instant.parse(cleaned).toEpochMilli()
        } catch (_: DateTimeParseException) {
            // Fall through to offset/local formatters.
        }
        try {
            return OffsetDateTime.parse(cleaned).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            // Fall through.
        }
        val dateTimeFormatters =
            if (dateOrder == CsvDateOrder.MDY) {
                UNAMBIGUOUS_DATE_TIME_FORMATTERS + MDY_DATE_TIME_FORMATTERS + DMY_DATE_TIME_FORMATTERS
            } else {
                UNAMBIGUOUS_DATE_TIME_FORMATTERS + DMY_DATE_TIME_FORMATTERS + MDY_DATE_TIME_FORMATTERS
            }
        for (formatter in dateTimeFormatters) {
            try {
                return LocalDateTime
                    .parse(cleaned, formatter)
                    .atZone(zoneId)
                    .toInstant()
                    .toEpochMilli()
            } catch (_: DateTimeParseException) {
                // Continue trying formatters.
            }
        }
        val dateFormatters =
            if (dateOrder == CsvDateOrder.MDY) {
                UNAMBIGUOUS_DATE_FORMATTERS + MDY_DATE_FORMATTERS + DMY_DATE_FORMATTERS
            } else {
                UNAMBIGUOUS_DATE_FORMATTERS + DMY_DATE_FORMATTERS + MDY_DATE_FORMATTERS
            }
        for (formatter in dateFormatters) {
            try {
                return LocalDate
                    .parse(cleaned, formatter)
                    .atStartOfDay(zoneId)
                    .toInstant()
                    .toEpochMilli()
            } catch (_: DateTimeParseException) {
                // Continue trying formatters.
            }
        }
        return null
    }

    internal fun parseSignedAmountPaise(
        rawValue: String,
        currencyCode: String = FinancialTransaction.DEFAULT_CURRENCY_CODE,
    ): ParsedAmount? {
        var cleaned = stripCsvFormulaQuote(rawValue).trim()
        if (cleaned.isEmpty()) return null
        var isNegative = false
        var hasExplicitSign = false
        var explicitDirection: TransactionDirection? = null

        if (cleaned.startsWith("(") && cleaned.endsWith(")")) {
            isNegative = true
            hasExplicitSign = true
            cleaned = cleaned.substring(1, cleaned.length - 1).trim()
        }
        when {
            cleaned.endsWith(" DR", ignoreCase = true) || cleaned.endsWith("DR", ignoreCase = true) -> {
                explicitDirection = TransactionDirection.DEBIT
                cleaned = cleaned.dropLast(2).trim()
            }
            cleaned.endsWith(" CR", ignoreCase = true) || cleaned.endsWith("CR", ignoreCase = true) -> {
                explicitDirection = TransactionDirection.CREDIT
                cleaned = cleaned.dropLast(2).trim()
            }
        }
        if (cleaned.startsWith("-")) {
            isNegative = !isNegative
            hasExplicitSign = true
            cleaned = cleaned.drop(1).trim()
        } else if (cleaned.startsWith("+")) {
            hasExplicitSign = true
            cleaned = cleaned.drop(1).trim()
        }
        cleaned = CURRENCY_SYMBOL_PREFIX_REGEX.replace(cleaned, "").trim()
        if (cleaned.startsWith("-")) {
            isNegative = !isNegative
            hasExplicitSign = true
            cleaned = cleaned.drop(1).trim()
        } else if (cleaned.startsWith("+")) {
            hasExplicitSign = true
            cleaned = cleaned.drop(1).trim()
        }
        val normalizedNumber = cleaned.replace(",", "").replace(" ", "")
        if (normalizedNumber.isEmpty()) return null
        val decimal = normalizedNumber.toBigDecimalOrNull() ?: return null
        val decimalScale = if (InrCurrencyFormatter.isZeroDecimalCurrency(currencyCode)) 0 else 2
        val minorUnits =
            try {
                decimal
                    .abs()
                    .movePointRight(decimalScale)
                    .setScale(0, RoundingMode.HALF_UP)
                    .longValueExact()
            } catch (_: ArithmeticException) {
                return null
            }
        val decimalNegative = decimal < BigDecimal.ZERO
        return ParsedAmount(
            absolutePaise = minorUnits,
            isNegative = isNegative || decimalNegative,
            explicitDirection = explicitDirection,
            hasExplicitSign = hasExplicitSign || decimalNegative,
        )
    }

    internal data class ParsedAmount(
        val absolutePaise: Long,
        val isNegative: Boolean,
        val explicitDirection: TransactionDirection?,
        val hasExplicitSign: Boolean = false,
    )

    private sealed interface RowParseOutcome {
        data class Valid(
            val candidate: CsvParsedRowCandidate,
        ) : RowParseOutcome

        data class Error(
            val reason: String,
        ) : RowParseOutcome
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod", "ReturnCount")
    private fun parseRow(
        record: CsvStreamRecord,
        mapping: CsvColumnMapping,
        preset: CsvImportSourcePreset,
        zoneId: ZoneId,
        dateOrder: CsvDateOrder,
    ): RowParseOutcome {
        val dateRaw = fieldAt(record.fields, mapping.dateColumnIndex)
        val occurredAt =
            parseDateToEpochMillis(dateRaw, zoneId, dateOrder)
                ?: return RowParseOutcome.Error(
                    "Invalid or missing date: '${AccountMaskValidator.redactAccountRuns(dateRaw).take(40)}'",
                )

        val merchantRawInput = stripCsvFormulaQuote(fieldAt(record.fields, mapping.merchantColumnIndex)).trim()
        if (merchantRawInput.isEmpty()) {
            return RowParseOutcome.Error("Missing merchant or description")
        }
        val merchantRedacted = AccountMaskValidator.redactAccountRuns(merchantRawInput)
        val merchantNormalized = MerchantNormalizer.normalize(merchantRedacted).ifEmpty { merchantRedacted.lowercase(Locale.US) }
        val merchantDisplayName =
            AccountMaskValidator.redactAccountRuns(
                MerchantNormalizer.toDisplayTitle(merchantRedacted).ifEmpty { merchantRedacted },
            )

        val currencyRaw = stripCsvFormulaQuote(fieldAt(record.fields, mapping.currencyColumnIndex)).trim().uppercase(Locale.US)
        val currencyCode =
            if (CURRENCY_CODE_REGEX.matches(currencyRaw)) {
                InrCurrencyFormatter.normalizeCurrencyCode(currencyRaw)
            } else {
                FinancialTransaction.DEFAULT_CURRENCY_CODE
            }

        val amountResolution =
            resolveAmountAndDirection(
                fields = record.fields,
                mapping = mapping,
                preset = preset,
                currencyCode = currencyCode,
            ) ?: return RowParseOutcome.Error("Invalid or missing amount")
        if (amountResolution.amountPaise <= 0L) {
            return RowParseOutcome.Error("Amount must be greater than zero")
        }

        val institutionRaw = stripCsvFormulaQuote(fieldAt(record.fields, mapping.institutionColumnIndex)).trim()
        val institution =
            AccountMaskValidator.redactAccountRuns(
                institutionRaw.ifEmpty { DEFAULT_IMPORTED_INSTITUTION },
            )

        val accountKind = parseAccountKind(fieldAt(record.fields, mapping.accountKindColumnIndex))
        val accountToken =
            fieldAt(record.fields, mapping.accountLast4ColumnIndex).ifBlank {
                institutionRaw
            }
        val last4 = extractSafeLast4OrUnknown(accountToken)
        val accountId = buildImportedAccountId(institution, accountKind, last4)

        val paymentRail = parsePaymentRail(fieldAt(record.fields, mapping.paymentRailColumnIndex))
        val state =
            resolveTransactionState(
                rawState = fieldAt(record.fields, mapping.stateColumnIndex),
                rawDirectionType = fieldAt(record.fields, mapping.directionColumnIndex),
                accountKind = accountKind,
                paymentRail = paymentRail,
            )
        val rrn =
            stripCsvFormulaQuote(fieldAt(record.fields, mapping.rrnColumnIndex))
                .trim()
                .takeIf { it.isNotEmpty() }
                ?.let { rawRrn ->
                    val digitsOnly = rawRrn.filter { it.isDigit() }
                    if (digitsOnly.length == 12) digitsOnly else AccountMaskValidator.redactAccountRuns(rawRrn)
                }
        val categoryName =
            stripCsvFormulaQuote(fieldAt(record.fields, mapping.categoryColumnIndex))
                .trim()
                .takeIf { it.isNotEmpty() }
                ?.let { AccountMaskValidator.redactAccountRuns(it) }
        val tags =
            stripCsvFormulaQuote(fieldAt(record.fields, mapping.tagsColumnIndex))
                .split('|', ';')
                .map { AccountMaskValidator.redactAccountRuns(it.trim()) }
                .filter { it.isNotEmpty() }
                .distinct()
        val note =
            stripCsvFormulaQuote(fieldAt(record.fields, mapping.noteColumnIndex))
                .trim()
                .takeIf { it.isNotEmpty() }
                ?.let { AccountMaskValidator.redactAccountRuns(it) }

        return RowParseOutcome.Valid(
            CsvParsedRowCandidate(
                lineNumber = record.lineNumber,
                occurredAtEpochMillis = occurredAt,
                merchantRaw = merchantRedacted,
                merchantNormalized = merchantNormalized,
                merchantDisplayName = merchantDisplayName,
                amountPaise = amountResolution.amountPaise,
                direction = amountResolution.direction,
                state = state,
                currencyCode = currencyCode,
                institution = institution,
                accountKind = accountKind,
                last4 = last4,
                accountId = accountId,
                paymentRail = paymentRail,
                rrn = rrn,
                categoryName = categoryName,
                tags = tags,
                note = note,
            ),
        )
    }

    private data class ResolvedAmountAndDirection(
        val amountPaise: Long,
        val direction: TransactionDirection,
    )

    @Suppress("ReturnCount")
    private fun resolveAmountAndDirection(
        fields: List<String>,
        mapping: CsvColumnMapping,
        preset: CsvImportSourcePreset,
        currencyCode: String,
    ): ResolvedAmountAndDirection? {
        val rawDirectionText = stripCsvFormulaQuote(fieldAt(fields, mapping.directionColumnIndex)).trim()
        val explicitColumnDirection = parseDirectionToken(rawDirectionText)

        if (mapping.amountMode == CsvAmountMode.SEPARATE_DEBIT_CREDIT) {
            val debitParsed = parseSignedAmountPaise(fieldAt(fields, mapping.debitColumnIndex), currencyCode)
            val creditParsed = parseSignedAmountPaise(fieldAt(fields, mapping.creditColumnIndex), currencyCode)
            val hasDebit = debitParsed != null && debitParsed.absolutePaise > 0L
            val hasCredit = creditParsed != null && creditParsed.absolutePaise > 0L
            if (!hasDebit && !hasCredit) return null
            val baseDirection =
                if (hasDebit) TransactionDirection.DEBIT else TransactionDirection.CREDIT
            val amountPaise = if (hasDebit) debitParsed!!.absolutePaise else creditParsed!!.absolutePaise
            return ResolvedAmountAndDirection(amountPaise = amountPaise, direction = baseDirection)
        }

        val parsed = parseSignedAmountPaise(fieldAt(fields, mapping.amountColumnIndex), currencyCode) ?: return null
        val baseDirection =
            when {
                parsed.hasExplicitSign ->
                    if (parsed.isNegative) TransactionDirection.DEBIT else TransactionDirection.CREDIT
                explicitColumnDirection != null -> explicitColumnDirection
                parsed.explicitDirection != null -> parsed.explicitDirection
                preset == CsvImportSourcePreset.PASSBOOK_EXPORT -> TransactionDirection.DEBIT
                parsed.isNegative -> TransactionDirection.DEBIT
                else -> TransactionDirection.CREDIT
            }
        val finalDirection = if (mapping.invertSign) invertDirection(baseDirection) else baseDirection
        return ResolvedAmountAndDirection(amountPaise = parsed.absolutePaise, direction = finalDirection)
    }

    private fun invertDirection(direction: TransactionDirection): TransactionDirection =
        when (direction) {
            TransactionDirection.DEBIT -> TransactionDirection.CREDIT
            TransactionDirection.CREDIT -> TransactionDirection.DEBIT
            TransactionDirection.NEUTRAL -> TransactionDirection.NEUTRAL
            TransactionDirection.NOTICE -> TransactionDirection.NOTICE
        }

    private fun parseDirectionToken(raw: String): TransactionDirection? {
        val lower = raw.trim().lowercase(Locale.US)
        if (lower.isEmpty()) return null
        return when {
            lower == "debit" || lower == "dr" || lower == "expense" || lower == "withdrawal" || lower == "outflow" ->
                TransactionDirection.DEBIT
            lower == "credit" || lower == "cr" || lower == "income" || lower == "deposit" || lower == "inflow" ->
                TransactionDirection.CREDIT
            else -> null
        }
    }

    private fun parseAccountKind(raw: String): AccountKind {
        val lower = stripCsvFormulaQuote(raw).trim().lowercase(Locale.US)
        return when {
            lower.contains("rupay") && lower.contains("credit") -> AccountKind.RUPAY_CREDIT_CARD
            lower.contains("credit") || lower.contains("card") || lower == "liability" -> AccountKind.CREDIT_CARD
            lower.contains("wallet") || lower.contains("cash") -> AccountKind.WALLET
            else -> AccountKind.BANK_ACCOUNT
        }
    }

    private fun parsePaymentRail(raw: String): PaymentRail {
        val normalized = stripCsvFormulaQuote(raw).trim().uppercase(Locale.US).replace(' ', '_')
        return PaymentRail.entries.firstOrNull { it.name == normalized } ?: PaymentRail.NEFT
    }

    private fun resolveTransactionState(
        rawState: String,
        rawDirectionType: String,
        accountKind: AccountKind,
        paymentRail: PaymentRail,
    ): FinancialTransactionState {
        val normalizedState = stripCsvFormulaQuote(rawState).trim().uppercase(Locale.US).replace(' ', '_')
        FinancialTransactionState.entries.firstOrNull { it.name == normalizedState }?.let { return it }
        if (rawDirectionType.contains("transfer", ignoreCase = true)) {
            return FinancialTransactionState.INTERNAL_TRANSFER
        }
        if (accountKind == AccountKind.RUPAY_CREDIT_CARD && paymentRail == PaymentRail.UPI) {
            return FinancialTransactionState.CREDIT_CARD_UPI_SPEND
        }
        return FinancialTransactionState.POSTED_EXPENSE
    }

    internal fun extractSafeLast4OrUnknown(rawToken: String): String {
        val cleaned = stripCsvFormulaQuote(rawToken)
        return try {
            val extracted = AccountMaskValidator.extractSafeLast4(cleaned)
            AccountMaskValidator.requireMaskedLast4(extracted)
        } catch (_: IllegalArgumentException) {
            AccountMaskValidator.requireMaskedLast4(UNKNOWN_LAST4)
        }
    }

    private fun stripCsvFormulaQuote(value: String): String = LEADING_CSV_NEUTRALIZE_QUOTE.replace(value, "")

    private fun fieldAt(
        fields: List<String>,
        index: Int?,
    ): String {
        if (index == null || index !in fields.indices) return ""
        return fields[index]
    }

    private fun normalizeHeader(raw: String): String =
        CAMEL_CASE_BOUNDARY_REGEX
            .replace(NUMBERED_PREFIX_REGEX.replace(raw.trim(), ""), "$1 $2")
            .lowercase(Locale.US)
            .replace(NON_ALPHANUM_REGEX, " ")
            .trim()

    private fun isPassbookHeader(normalizedHeaders: List<String>): Boolean {
        if (normalizedHeaders.size < PASSBOOK_HEADER_COLUMNS.size) return false
        val expected = PASSBOOK_HEADER_COLUMNS.map { it.replace('_', ' ') }
        return expected.indices.all { idx -> normalizedHeaders[idx] == expected[idx] }
    }

    private fun isBluecoinsAdvancedHeader(normalizedHeaders: List<String>): Boolean {
        val hasType = normalizedHeaders.firstOrNull() == "type"
        val hasPayee = normalizedHeaders.any { it == "item or payee" || it == "title" }
        val hasCurrency = normalizedHeaders.any { it == "currency" }
        val hasConversionRate = normalizedHeaders.any { it == "conversion rate" || it == "exchange rate" }
        return hasType && hasPayee && hasCurrency && hasConversionRate && normalizedHeaders.size >= 14
    }

    private fun isBluecoinsStandardHeader(normalizedHeaders: List<String>): Boolean {
        val hasType = normalizedHeaders.firstOrNull() == "type"
        val hasDate = normalizedHeaders.getOrNull(1) == "date"
        val hasPayee = normalizedHeaders.getOrNull(2)?.let { it == "item or payee" || it == "title" } == true
        val hasAmount = normalizedHeaders.getOrNull(3) == "amount"
        return hasType && hasDate && hasPayee && hasAmount && normalizedHeaders.size >= 10
    }

    private fun passbookColumnMapping(): CsvColumnMapping =
        CsvColumnMapping(
            dateColumnIndex = 0,
            merchantColumnIndex = 1,
            categoryColumnIndex = 2,
            directionColumnIndex = 3,
            currencyColumnIndex = 4,
            amountMode = CsvAmountMode.SINGLE_SIGNED,
            amountColumnIndex = 5,
            institutionColumnIndex = 8,
            accountKindColumnIndex = 9,
            accountLast4ColumnIndex = 10,
            paymentRailColumnIndex = 11,
            stateColumnIndex = 12,
            rrnColumnIndex = 13,
            tagsColumnIndex = 14,
            noteColumnIndex = 15,
        )

    private fun bluecoinsStandardMapping(normalizedHeaders: List<String>): CsvColumnMapping =
        CsvColumnMapping(
            directionColumnIndex = findIndex(normalizedHeaders, "type") ?: 0,
            dateColumnIndex = findIndex(normalizedHeaders, "date") ?: 1,
            merchantColumnIndex = findIndex(normalizedHeaders, "item or payee", "title") ?: 2,
            amountMode = CsvAmountMode.SINGLE_SIGNED,
            amountColumnIndex = findIndex(normalizedHeaders, "amount") ?: 3,
            categoryColumnIndex = findIndex(normalizedHeaders, "category", "parent category") ?: 5,
            accountKindColumnIndex = findIndex(normalizedHeaders, "account type") ?: 6,
            institutionColumnIndex = findIndex(normalizedHeaders, "account") ?: 7,
            accountLast4ColumnIndex = findIndex(normalizedHeaders, "account") ?: 7,
            noteColumnIndex = findIndex(normalizedHeaders, "notes", "note") ?: 8,
            tagsColumnIndex = findIndex(normalizedHeaders, "label", "labels", "tags") ?: 9,
        )

    private fun bluecoinsAdvancedMapping(normalizedHeaders: List<String>): CsvColumnMapping =
        CsvColumnMapping(
            directionColumnIndex = findIndex(normalizedHeaders, "type") ?: 0,
            dateColumnIndex = findIndex(normalizedHeaders, "date") ?: 1,
            merchantColumnIndex = findIndex(normalizedHeaders, "item or payee", "title") ?: 2,
            amountMode = CsvAmountMode.SINGLE_SIGNED,
            amountColumnIndex = findIndex(normalizedHeaders, "amount") ?: 3,
            currencyColumnIndex = findIndex(normalizedHeaders, "currency") ?: 4,
            categoryColumnIndex = findIndex(normalizedHeaders, "category", "parent category") ?: 7,
            accountKindColumnIndex = findIndex(normalizedHeaders, "account type") ?: 8,
            institutionColumnIndex = findIndex(normalizedHeaders, "account") ?: 9,
            accountLast4ColumnIndex = findIndex(normalizedHeaders, "account") ?: 9,
            noteColumnIndex = findIndex(normalizedHeaders, "notes", "note") ?: 10,
            tagsColumnIndex = findIndex(normalizedHeaders, "label", "labels", "tags") ?: 11,
        )

    private fun inferCustomColumnMapping(normalizedHeaders: List<String>): CsvColumnMapping {
        val dateIdx =
            findIndex(
                normalizedHeaders,
                "date",
                "txn date",
                "transaction date",
                "value date",
                "occurred at",
                "occurred at utc",
                "timestamp",
                "posting date",
            )
        val merchantIdx =
            findIndex(
                normalizedHeaders,
                "merchant",
                "description",
                "narration",
                "particulars",
                "payee",
                "item or payee",
                "details",
                "transaction remarks",
                "remarks",
            )
        val directionIdx =
            findIndex(
                normalizedHeaders,
                "direction",
                "type",
                "dr cr",
                "cr dr",
                "debit credit",
                "credit debit",
                "txn type",
                "transaction type",
            )
        val debitExcluded = setOfNotNull(directionIdx)
        val debitIdx =
            findIndexFiltered(
                normalizedHeaders = normalizedHeaders,
                excludedIndices = debitExcluded,
                predicate = { !isDualDirectionHeader(it) },
                aliases =
                    arrayOf(
                        "debit",
                        "withdrawal",
                        "withdrawal amt",
                        "debit amount",
                        "dr",
                        "dr amount",
                        "paid out",
                    ),
            )
        val creditExcluded = setOfNotNull(directionIdx, debitIdx)
        val creditIdx =
            findIndexFiltered(
                normalizedHeaders = normalizedHeaders,
                excludedIndices = creditExcluded,
                predicate = { !isDualDirectionHeader(it) },
                aliases =
                    arrayOf(
                        "credit",
                        "deposit",
                        "deposit amt",
                        "credit amount",
                        "cr",
                        "cr amount",
                        "paid in",
                    ),
            )
        val amountIdx =
            findIndexFiltered(
                normalizedHeaders = normalizedHeaders,
                excludedIndices = setOfNotNull(directionIdx),
                aliases = arrayOf("amount", "txn amount", "transaction amount", "amt"),
            )
        val useSeparate = (debitIdx != null || creditIdx != null) && (debitIdx != null && creditIdx != null || amountIdx == null)
        return CsvColumnMapping(
            dateColumnIndex = dateIdx,
            merchantColumnIndex = merchantIdx,
            amountMode = if (useSeparate) CsvAmountMode.SEPARATE_DEBIT_CREDIT else CsvAmountMode.SINGLE_SIGNED,
            amountColumnIndex = amountIdx,
            debitColumnIndex = debitIdx,
            creditColumnIndex = creditIdx,
            directionColumnIndex = directionIdx,
            currencyColumnIndex = findIndex(normalizedHeaders, "currency", "ccy", "curr"),
            institutionColumnIndex = findIndex(normalizedHeaders, "institution", "bank", "bank name", "account", "account name"),
            accountKindColumnIndex = findIndex(normalizedHeaders, "account kind", "account type"),
            accountLast4ColumnIndex =
                findIndex(
                    normalizedHeaders,
                    "account last4",
                    "last4",
                    "account no",
                    "account number",
                    "card no",
                    "account",
                ),
            paymentRailColumnIndex = findIndex(normalizedHeaders, "payment rail", "mode", "channel", "payment mode"),
            stateColumnIndex = findIndex(normalizedHeaders, "state", "status"),
            categoryColumnIndex = findIndex(normalizedHeaders, "category", "expense category"),
            rrnColumnIndex =
                findIndex(
                    normalizedHeaders,
                    "rrn",
                    "utr",
                    "ref no",
                    "reference",
                    "reference no",
                    "chq ref no",
                    "cheque ref no",
                ),
            tagsColumnIndex = findIndex(normalizedHeaders, "tags", "tag", "label", "labels"),
            noteColumnIndex = findIndex(normalizedHeaders, "note", "notes", "memo", "comment"),
        )
    }

    private fun findIndex(
        normalizedHeaders: List<String>,
        vararg aliases: String,
    ): Int? =
        findIndexFiltered(
            normalizedHeaders = normalizedHeaders,
            aliases = aliases,
        )

    private fun findIndexFiltered(
        normalizedHeaders: List<String>,
        excludedIndices: Set<Int> = emptySet(),
        predicate: (String) -> Boolean = { true },
        aliases: Array<out String>,
    ): Int? {
        for (alias in aliases) {
            val exact =
                normalizedHeaders.indices.firstOrNull { idx ->
                    idx !in excludedIndices && predicate(normalizedHeaders[idx]) && normalizedHeaders[idx] == alias
                }
            if (exact != null) return exact
        }
        for (alias in aliases) {
            val phraseMatch =
                normalizedHeaders.indices.firstOrNull { idx ->
                    idx !in excludedIndices &&
                        predicate(normalizedHeaders[idx]) &&
                        containsWholePhrase(normalizedHeaders[idx], alias)
                }
            if (phraseMatch != null) return phraseMatch
        }
        return null
    }

    private fun containsWholePhrase(
        normalizedHeader: String,
        alias: String,
    ): Boolean {
        if (normalizedHeader == alias) return true
        if (normalizedHeader.startsWith("$alias ")) return true
        if (normalizedHeader.endsWith(" $alias")) return true
        return normalizedHeader.contains(" $alias ")
    }

    private fun isDualDirectionHeader(normalizedHeader: String): Boolean {
        val tokens = normalizedHeader.split(' ')
        val hasDebit = tokens.any { it in DEBIT_HEADER_TOKENS }
        val hasCredit = tokens.any { it in CREDIT_HEADER_TOKENS }
        return hasDebit && hasCredit
    }

    private data class CurrencyRrnKey(
        val currencyCode: String,
        val rrn: String,
    )

    private data class CurrencyAmountKey(
        val currencyCode: String,
        val amountPaise: Long,
        val direction: TransactionDirection,
    )

    private data class ExactMerchantKey(
        val currencyCode: String,
        val amountPaise: Long,
        val direction: TransactionDirection,
        val localDate: LocalDate,
        val merchantNormalized: String,
    )

    internal data class DuplicateFingerprint(
        val id: String,
        val isImported: Boolean,
        val occurredAtEpochMillis: Long,
        val localDate: LocalDate,
        val amountPaise: Long,
        val currencyCode: String,
        val direction: TransactionDirection,
        val last4: String,
        val merchantNormalized: String,
        val rrn: String?,
    ) {
        companion object {
            fun fromTransaction(
                txn: FinancialTransaction,
                zoneId: ZoneId,
            ): DuplicateFingerprint =
                DuplicateFingerprint(
                    id = txn.id,
                    isImported = isImportedCsvTransaction(txn),
                    occurredAtEpochMillis = txn.occurredAtEpochMillis,
                    localDate = Instant.ofEpochMilli(txn.occurredAtEpochMillis).atZone(zoneId).toLocalDate(),
                    amountPaise = txn.amountPaise,
                    currencyCode = InrCurrencyFormatter.normalizeCurrencyCode(txn.currencyCode),
                    direction = txn.direction,
                    last4 = txn.last4,
                    merchantNormalized = txn.merchantNormalized.lowercase(Locale.US),
                    rrn = txn.rrn?.trim()?.takeIf { it.isNotEmpty() },
                )

            fun fromCandidate(
                candidate: CsvParsedRowCandidate,
                zoneId: ZoneId,
            ): DuplicateFingerprint =
                DuplicateFingerprint(
                    id = "line:${candidate.lineNumber}",
                    isImported = true,
                    occurredAtEpochMillis = candidate.occurredAtEpochMillis,
                    localDate = Instant.ofEpochMilli(candidate.occurredAtEpochMillis).atZone(zoneId).toLocalDate(),
                    amountPaise = candidate.amountPaise,
                    currencyCode = InrCurrencyFormatter.normalizeCurrencyCode(candidate.currencyCode),
                    direction = candidate.direction,
                    last4 = candidate.last4,
                    merchantNormalized = candidate.merchantNormalized.lowercase(Locale.US),
                    rrn = candidate.rrn?.trim()?.takeIf { it.isNotEmpty() },
                )
        }
    }

    class DuplicateLookupIndex internal constructor() {
        private val byRrn = HashMap<CurrencyRrnKey, MutableList<DuplicateFingerprint>>()
        private val byExactMerchant = HashMap<ExactMerchantKey, MutableList<DuplicateFingerprint>>()
        private val byAmount = HashMap<CurrencyAmountKey, HashMap<LocalDate, MutableList<DuplicateFingerprint>>>()

        internal fun add(fingerprint: DuplicateFingerprint) {
            val rrn = fingerprint.rrn
            if (rrn != null) {
                byRrn
                    .getOrPut(CurrencyRrnKey(fingerprint.currencyCode, rrn)) { ArrayList(2) }
                    .add(fingerprint)
            }
            if (fingerprint.merchantNormalized.isNotEmpty()) {
                val exactKey =
                    ExactMerchantKey(
                        currencyCode = fingerprint.currencyCode,
                        amountPaise = fingerprint.amountPaise,
                        direction = fingerprint.direction,
                        localDate = fingerprint.localDate,
                        merchantNormalized = fingerprint.merchantNormalized,
                    )
                byExactMerchant.getOrPut(exactKey) { ArrayList(2) }.add(fingerprint)
            }
            val dateBuckets =
                byAmount.getOrPut(
                    CurrencyAmountKey(fingerprint.currencyCode, fingerprint.amountPaise, fingerprint.direction),
                ) { HashMap(2) }
            dateBuckets.getOrPut(fingerprint.localDate) { ArrayList(2) }.add(fingerprint)
        }

        internal fun matchExisting(candidate: DuplicateFingerprint): Pair<CsvDuplicateMatchReason, String>? {
            findRrnMatch(candidate)?.let { rrnMatch ->
                return CsvDuplicateMatchReason.RRN_MATCH to rrnMatch.id
            }
            findFuzzyMatch(candidate)?.let { existing ->
                val reason =
                    if (existing.isImported) {
                        CsvDuplicateMatchReason.PREVIOUS_IMPORT_OVERLAP
                    } else {
                        CsvDuplicateMatchReason.SMS_OVERLAP
                    }
                return reason to existing.id
            }
            return null
        }

        internal fun matchIntraFile(candidate: DuplicateFingerprint): Pair<CsvDuplicateMatchReason, String>? {
            findRrnMatch(candidate)?.let { rrnMatch ->
                return CsvDuplicateMatchReason.INTRA_FILE_DUPLICATE to rrnMatch.id
            }
            findFuzzyMatch(candidate)?.let { earlier ->
                return CsvDuplicateMatchReason.INTRA_FILE_DUPLICATE to earlier.id
            }
            return null
        }

        private fun findRrnMatch(candidate: DuplicateFingerprint): DuplicateFingerprint? {
            val rrn = candidate.rrn ?: return null
            val bucket = byRrn[CurrencyRrnKey(candidate.currencyCode, rrn)] ?: return null
            return bucket.firstOrNull { existing ->
                existing.amountPaise == candidate.amountPaise && existing.currencyCode == candidate.currencyCode
            }
        }

        private fun findExactMerchantMatch(candidate: DuplicateFingerprint): DuplicateFingerprint? {
            if (candidate.merchantNormalized.isEmpty()) return null
            for (dayOffset in FUZZY_DATE_OFFSETS) {
                val key =
                    ExactMerchantKey(
                        currencyCode = candidate.currencyCode,
                        amountPaise = candidate.amountPaise,
                        direction = candidate.direction,
                        localDate = candidate.localDate.plusDays(dayOffset),
                        merchantNormalized = candidate.merchantNormalized,
                    )
                val bucket = byExactMerchant[key] ?: continue
                var checked = 0
                for (existing in bucket) {
                    if (isFuzzyMatch(candidate, existing)) {
                        return existing
                    }
                    checked++
                    if (checked >= MAX_FUZZY_SCAN_PER_BUCKET) break
                }
            }
            return null
        }

        private fun findFuzzyMatch(candidate: DuplicateFingerprint): DuplicateFingerprint? {
            findExactMerchantMatch(candidate)?.let { return it }
            val dateBuckets =
                byAmount[CurrencyAmountKey(candidate.currencyCode, candidate.amountPaise, candidate.direction)]
                    ?: return null
            for (dayOffset in FUZZY_DATE_OFFSETS) {
                val bucket = dateBuckets[candidate.localDate.plusDays(dayOffset)] ?: continue
                var checked = 0
                for (existing in bucket) {
                    if (isFuzzyMatch(candidate, existing)) {
                        return existing
                    }
                    checked++
                    if (checked >= MAX_FUZZY_SCAN_PER_BUCKET) break
                }
            }
            return null
        }

        companion object {
            private const val MAX_FUZZY_SCAN_PER_BUCKET: Int = 64
            private val FUZZY_DATE_OFFSETS = longArrayOf(0L, -1L, 1L)

            fun fromTransactions(
                transactions: List<FinancialTransaction>,
                zoneId: ZoneId = ZoneId.systemDefault(),
            ): DuplicateLookupIndex {
                val index = DuplicateLookupIndex()
                for (txn in transactions) {
                    index.add(DuplicateFingerprint.fromTransaction(txn, zoneId))
                }
                return index
            }
        }
    }

    private fun detectDuplicate(
        candidateFp: DuplicateFingerprint,
        existingIndex: DuplicateLookupIndex,
        intraFileIndex: DuplicateLookupIndex,
    ): Pair<CsvDuplicateMatchReason, String>? = existingIndex.matchExisting(candidateFp) ?: intraFileIndex.matchIntraFile(candidateFp)

    private fun isFuzzyMatch(
        a: DuplicateFingerprint,
        b: DuplicateFingerprint,
    ): Boolean {
        if (a.currencyCode != b.currencyCode || a.amountPaise != b.amountPaise || a.direction != b.direction) {
            return false
        }
        val sameDateOrWithin24h =
            a.localDate == b.localDate ||
                abs(a.occurredAtEpochMillis - b.occurredAtEpochMillis) <= DUPLICATE_TIME_WINDOW_MILLIS
        if (!sameDateOrWithin24h) return false
        val compatibleLast4 =
            a.last4 == b.last4 || a.last4 == UNKNOWN_LAST4 || b.last4 == UNKNOWN_LAST4
        if (!compatibleLast4) return false
        return merchantsMatch(a.merchantNormalized, b.merchantNormalized)
    }

    private fun merchantsMatch(
        a: String,
        b: String,
    ): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        val shorter = if (a.length <= b.length) a else b
        val longer = if (a.length <= b.length) b else a
        return shorter.length >= 3 && longer.contains(shorter)
    }
}
