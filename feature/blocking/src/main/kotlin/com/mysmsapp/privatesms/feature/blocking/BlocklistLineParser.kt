package com.mysmsapp.privatesms.feature.blocking

import java.util.Locale

internal object BlocklistLineParser {
    private val HEADER_TOKENS =
        setOf(
            "number",
            "phone",
            "phone_number",
            "sender",
            "address",
            "pattern",
            "value",
            "rule",
            "type",
            "rule_type",
            "kind",
            "list",
            "list_type",
            "category",
            "name",
        )

    private val VALUE_HEADER_TOKENS =
        setOf("pattern", "number", "phone", "phone_number", "sender", "address", "value", "rule")

    private val TYPE_HEADER_TOKENS =
        setOf("type", "rule_type", "kind", "list", "list_type", "category")

    private val WHITELIST_TOKENS =
        setOf("whitelist", "trusted", "allow", "allowlist", "trusted_sender", "white")

    private val BLACKLIST_TOKENS =
        setOf("blacklist", "block", "blocklist", "blocked", "black", "exact", "sender", "number", "phone")

    fun parseTxt(
        trimmed: String,
        maxRows: Int,
    ): BlocklistParseResult {
        val accumulator = ImportParseAccumulator()
        var processedRows = 0
        for (rawLine in trimmed.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            processedRows++
            if (processedRows > maxRows) {
                return BlocklistParseResult.Failure(BlocklistTransferErrorReason.TOO_MANY_ROWS)
            }
            val inferredKind =
                if (line.contains('*') || line.contains('?')) {
                    BlockingRuleKind.WILDCARD
                } else {
                    BlockingRuleKind.SENDER
                }
            val candidate = BlocklistTransferCodec.normalizeRule(inferredKind, line)
            if (candidate == null) {
                accumulator.skippedInvalidCount++
            } else {
                accumulator.addRule(candidate)
            }
        }
        return BlocklistParseResult.Success(accumulator.build(BlocklistImportFormat.TXT))
    }

    fun parseCsv(
        trimmed: String,
        maxRows: Int,
    ): BlocklistParseResult {
        val accumulator = ImportParseAccumulator()
        var processedRows = 0
        var headerMapping: CsvHeaderMapping? = null
        var firstNonCommentSeen = false

        for (rawLine in trimmed.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val fields = splitCsvLine(line)
            if (!firstNonCommentSeen) {
                firstNonCommentSeen = true
                val detected = detectHeaderMapping(fields)
                if (detected != null) {
                    headerMapping = detected
                    continue
                }
            }
            processedRows++
            if (processedRows > maxRows) {
                return BlocklistParseResult.Failure(BlocklistTransferErrorReason.TOO_MANY_ROWS)
            }
            parseCsvRow(fields, headerMapping, accumulator)
        }
        return BlocklistParseResult.Success(accumulator.build(BlocklistImportFormat.CSV))
    }

    private fun parseCsvRow(
        fields: List<String>,
        headerMapping: CsvHeaderMapping?,
        accumulator: ImportParseAccumulator,
    ) {
        val (rawValue, rawType) = extractCsvValueAndType(fields, headerMapping)
        if (rawValue.isBlank() && !rawType.equals("NON_NUMERIC", ignoreCase = true)) {
            accumulator.skippedInvalidCount++
            return
        }
        val normalizedType = rawType.trim().lowercase(Locale.ROOT)
        if (normalizedType in WHITELIST_TOKENS) {
            val trusted = BlocklistTransferCodec.normalizeTrustedSender(rawValue)
            if (trusted == null) {
                accumulator.skippedInvalidCount++
            } else {
                accumulator.addTrustedSender(trusted)
            }
            return
        }
        val kind = resolveCsvRuleKind(normalizedType, rawValue)
        if (kind == null) {
            accumulator.skippedInvalidCount++
            return
        }
        val candidate = BlocklistTransferCodec.normalizeRule(kind, rawValue)
        if (candidate == null) {
            accumulator.skippedInvalidCount++
        } else {
            accumulator.addRule(candidate)
        }
    }

    private fun extractCsvValueAndType(
        fields: List<String>,
        headerMapping: CsvHeaderMapping?,
    ): Pair<String, String> {
        if (headerMapping != null) {
            val value = fields.getOrNull(headerMapping.valueIndex).orEmpty().trim()
            val type =
                headerMapping.typeIndex
                    ?.let { fields.getOrNull(it) }
                    .orEmpty()
                    .trim()
            return value to type
        }
        val cleaned = fields.map { it.trim() }
        if (cleaned.size == 1) {
            return cleaned[0] to ""
        }
        val firstLower = cleaned[0].lowercase(Locale.ROOT)
        val secondLower = cleaned[1].lowercase(Locale.ROOT)
        val thirdLower = cleaned.getOrNull(2)?.lowercase(Locale.ROOT).orEmpty()
        return when {
            isKnownTypeToken(firstLower) -> cleaned[1] to cleaned[0]
            isKnownTypeToken(secondLower) -> cleaned[0] to cleaned[1]
            cleaned.size >= 3 && isKnownTypeToken(thirdLower) -> cleaned[0] to cleaned[2]
            else -> cleaned[0] to cleaned[1]
        }
    }

    private fun isKnownTypeToken(token: String): Boolean =
        token in WHITELIST_TOKENS ||
            token in BLACKLIST_TOKENS ||
            resolveExplicitRuleKind(token) != null

    private fun resolveCsvRuleKind(
        normalizedType: String,
        rawValue: String,
    ): BlockingRuleKind? {
        if (normalizedType.isEmpty() || normalizedType in BLACKLIST_TOKENS) {
            return if (rawValue.contains('*') || rawValue.contains('?')) {
                BlockingRuleKind.WILDCARD
            } else {
                BlockingRuleKind.SENDER
            }
        }
        return resolveExplicitRuleKind(normalizedType)
    }

    private fun resolveExplicitRuleKind(normalizedType: String): BlockingRuleKind? =
        when (normalizedType) {
            "header", "alphanumeric", "sender_id" -> BlockingRuleKind.HEADER
            "prefix", "begins_with", "starts_with" -> BlockingRuleKind.PREFIX
            "keyword", "contains", "text" -> BlockingRuleKind.KEYWORD
            "wildcard", "glob" -> BlockingRuleKind.WILDCARD
            "non_numeric", "non-numeric", "nonnumeric" -> BlockingRuleKind.NON_NUMERIC
            "international_prefix", "intl_prefix", "international" -> BlockingRuleKind.INTERNATIONAL_PREFIX
            "regex", "regexp", "regular_expression" -> BlockingRuleKind.REGEX
            else -> BlockingRuleKind.fromStorageType(normalizedType.uppercase(Locale.ROOT))
        }

    private fun detectHeaderMapping(fields: List<String>): CsvHeaderMapping? {
        val normalized = fields.map { it.trim().lowercase(Locale.ROOT) }
        val recognizedCount = normalized.count { it in HEADER_TOKENS }
        if (recognizedCount == 0) return null
        val valueIndex = normalized.indexOfFirst { it in VALUE_HEADER_TOKENS }
        if (valueIndex < 0) return null
        val typeIndex = normalized.indexOfFirst { it in TYPE_HEADER_TOKENS }.takeIf { it >= 0 }
        return CsvHeaderMapping(valueIndex = valueIndex, typeIndex = typeIndex)
    }

    private fun splitCsvLine(line: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var index = 0
        while (index < line.length) {
            val ch = line[index]
            if (inQuotes && ch == '"' && line.getOrNull(index + 1) == '"') {
                current.append('"')
                index += 2
                continue
            }
            if (ch == '"') {
                inQuotes = !inQuotes
            } else if (ch == ',' && !inQuotes) {
                result.add(current.toString())
                current.setLength(0)
            } else {
                current.append(ch)
            }
            index++
        }
        result.add(current.toString())
        return result
    }

    private data class CsvHeaderMapping(
        val valueIndex: Int,
        val typeIndex: Int?,
    )
}
