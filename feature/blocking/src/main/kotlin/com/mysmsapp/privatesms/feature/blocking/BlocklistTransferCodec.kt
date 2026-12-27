package com.mysmsapp.privatesms.feature.blocking

import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale

internal object BlocklistTransferCodec {
    const val CURRENT_SCHEMA_VERSION = 1
    const val MAX_IMPORT_BYTES = 2 * 1024 * 1024
    const val MAX_IMPORT_ROWS = 10_000
    const val DEFAULT_EXPORT_FILE_NAME = "mysmsapp-blocklist.json"

    private const val STREAM_BUFFER_SIZE = 8 * 1024
    private const val MAX_PATTERN_LENGTH = 256
    private const val UTF8_BOM = '\uFEFF'

    private const val KEY_SCHEMA_VERSION = "schemaVersion"
    private const val KEY_EXPORTED_AT = "exportedAtEpochMillis"
    private const val KEY_BLOCK_RULES = "blockRules"
    private const val KEY_TRUSTED_SENDERS = "trustedSenders"
    private const val KEY_RULE_TYPE = "ruleType"
    private const val KEY_PATTERN = "pattern"
    private const val KEY_CREATED_AT = "createdAtEpochMillis"
    internal const val KEY_IS_ENABLED = "isEnabled"

    fun encodeToJson(
        rules: List<BlockRuleItem>,
        trustedSenders: List<String>,
        exportedAtEpochMillis: Long = System.currentTimeMillis(),
    ): String {
        val rulesArray = JSONArray()
        for (rule in rules) {
            val item = JSONObject()
            item.put(KEY_RULE_TYPE, rule.kind.storageType)
            item.put(KEY_PATTERN, rule.pattern)
            item.put(KEY_CREATED_AT, rule.createdAtEpochMillis)
            item.put(KEY_IS_ENABLED, rule.isEnabled)
            rulesArray.put(item)
        }
        val trustedArray = JSONArray()
        for (sender in trustedSenders) {
            val cleaned = TrustedSenderMatcher.normalizeForStorage(sender)
            if (cleaned.isNotEmpty()) {
                trustedArray.put(cleaned)
            }
        }
        val root = JSONObject()
        root.put(KEY_SCHEMA_VERSION, CURRENT_SCHEMA_VERSION)
        root.put(KEY_EXPORTED_AT, exportedAtEpochMillis)
        root.put(KEY_BLOCK_RULES, rulesArray)
        root.put(KEY_TRUSTED_SENDERS, trustedArray)
        return root.toString(2)
    }

    fun parseStream(
        inputStream: InputStream,
        fileNameHint: String? = null,
        maxBytes: Int = MAX_IMPORT_BYTES,
        maxRows: Int = MAX_IMPORT_ROWS,
    ): BlocklistParseResult {
        val rawBytes =
            readBoundedBytes(inputStream, maxBytes)
                ?: return BlocklistParseResult.Failure(BlocklistTransferErrorReason.FILE_TOO_LARGE)
        val rawText = String(rawBytes, Charsets.UTF_8).removePrefix(UTF8_BOM.toString())
        return parseText(rawText = rawText, fileNameHint = fileNameHint, maxRows = maxRows)
    }

    fun parseText(
        rawText: String,
        fileNameHint: String? = null,
        maxRows: Int = MAX_IMPORT_ROWS,
    ): BlocklistParseResult {
        val trimmed = rawText.removePrefix(UTF8_BOM.toString()).trim()
        if (trimmed.isEmpty()) {
            return BlocklistParseResult.Failure(BlocklistTransferErrorReason.EMPTY_FILE)
        }
        return when (detectFormat(trimmed, fileNameHint)) {
            BlocklistImportFormat.JSON -> parseJson(trimmed, maxRows)
            BlocklistImportFormat.CSV -> BlocklistLineParser.parseCsv(trimmed, maxRows)
            BlocklistImportFormat.TXT -> BlocklistLineParser.parseTxt(trimmed, maxRows)
            BlocklistImportFormat.SYSTEM_BLOCKLIST ->
                BlocklistParseResult.Failure(BlocklistTransferErrorReason.UNREADABLE_STREAM)
        }
    }

    fun computePreview(
        parsed: ParsedBlocklistImport,
        existingRules: List<BlockRuleItem>,
        existingTrustedSenders: List<String>,
    ): BlocklistImportPreviewData {
        val existingRuleKeys = collectExistingRuleKeys(existingRules)
        val existingSenderDedupKeys = collectExistingSenderDedupKeys(parsed.format, existingRules)
        val (existingTrustedComparisonKeys, existingTrustedNormalizedAddresses) =
            collectExistingTrustedKeys(existingTrustedSenders)

        var newRules = 0
        var existingDuplicateRules = 0
        for (rule in parsed.rules) {
            if (isDuplicatePreviewRule(parsed.format, rule, existingRuleKeys, existingSenderDedupKeys)) {
                existingDuplicateRules++
            } else {
                newRules++
            }
        }

        var newTrusted = 0
        var existingDuplicateTrusted = 0
        for (sender in parsed.trustedSenders) {
            val isExisting =
                sender.comparisonKey in existingTrustedComparisonKeys ||
                    sender.normalizedAddress in existingTrustedNormalizedAddresses
            if (isExisting) existingDuplicateTrusted++ else newTrusted++
        }

        return BlocklistImportPreviewData(
            parsed = parsed,
            mergeCounts =
                BlocklistImportModeCounts(
                    newRulesCount = newRules,
                    newTrustedSendersCount = newTrusted,
                    duplicateCount = parsed.inFileDuplicateCount + existingDuplicateRules + existingDuplicateTrusted,
                    skippedInvalidCount = parsed.skippedInvalidCount,
                ),
            replaceCounts =
                BlocklistImportModeCounts(
                    newRulesCount = parsed.rules.size,
                    newTrustedSendersCount = parsed.trustedSenders.size,
                    duplicateCount = parsed.inFileDuplicateCount,
                    skippedInvalidCount = parsed.skippedInvalidCount,
                ),
            existingRulesCount = existingRules.size,
            existingTrustedSendersCount = existingTrustedSenders.size,
        )
    }

    internal fun normalizeRule(
        kind: BlockingRuleKind,
        rawPattern: String,
    ): ImportedBlockRuleCandidate? {
        val cleaned = rawPattern.trim()
        if (cleaned.length > MAX_PATTERN_LENGTH) return null
        if (cleaned.any { it.isISOControl() }) return null
        if (kind.isExtended) {
            val validation = ExtendedBlockRuleMatcher.validateAndNormalize(kind, cleaned)
            val valid = validation as? ExtendedRuleValidationResult.Valid ?: return null
            return ImportedBlockRuleCandidate(
                kind = kind,
                displayPattern = valid.rule.displayPattern,
                normalizedPattern = valid.rule.normalizedPattern,
            )
        }
        if (cleaned.isEmpty()) return null
        if (kind == BlockingRuleKind.KEYWORD && cleaned.length < BlockingRepository.MIN_KEYWORD_RULE_LENGTH) {
            return null
        }
        if (!cleaned.any { it.isLetterOrDigit() }) return null
        val patternForNormalization =
            if ((kind == BlockingRuleKind.SENDER || kind == BlockingRuleKind.PREFIX) &&
                cleaned.none { it.isLetter() }
            ) {
                cleaned.replace("(", "").replace(")", "")
            } else {
                cleaned
            }
        val normalized = BlockRuleMatcher.normalizePattern(kind.legacyType, patternForNormalization)
        if (normalized.isEmpty()) return null
        return ImportedBlockRuleCandidate(
            kind = kind,
            displayPattern = cleaned,
            normalizedPattern = normalized,
        )
    }

    internal fun normalizeTrustedSender(rawSender: String): ImportedTrustedSenderCandidate? {
        val display = TrustedSenderMatcher.normalizeForStorage(rawSender)
        if (display.isEmpty() || display.length > MAX_PATTERN_LENGTH) return null
        if (display.any { it.isISOControl() }) return null
        if (!display.any { it.isLetterOrDigit() }) return null
        val comparisonKey = TrustedSenderMatcher.normalizeComparisonKey(display)
        val normalizedAddress = BlockRuleMatcher.normalizeTrustedSenderAddress(display)
        if (comparisonKey.isEmpty() || normalizedAddress.isEmpty()) return null
        return ImportedTrustedSenderCandidate(
            displayAddress = display,
            comparisonKey = comparisonKey,
            normalizedAddress = normalizedAddress,
        )
    }

    private fun readBoundedBytes(
        inputStream: InputStream,
        maxBytes: Int,
    ): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(STREAM_BUFFER_SIZE)
        var total = 0
        while (true) {
            val read = inputStream.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun detectFormat(
        trimmed: String,
        fileNameHint: String?,
    ): BlocklistImportFormat {
        val lowerHint = fileNameHint?.lowercase(Locale.ROOT).orEmpty()
        if (trimmed.startsWith("{") || trimmed.startsWith("[") || lowerHint.endsWith(".json")) {
            return BlocklistImportFormat.JSON
        }
        if (lowerHint.endsWith(".csv")) {
            return BlocklistImportFormat.CSV
        }
        val firstContentLine =
            trimmed
                .lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                .orEmpty()
        return if (firstContentLine.contains(',')) {
            BlocklistImportFormat.CSV
        } else {
            BlocklistImportFormat.TXT
        }
    }

    private fun parseJson(
        trimmed: String,
        maxRows: Int,
    ): BlocklistParseResult {
        val root =
            try {
                JSONObject(trimmed)
            } catch (_: JSONException) {
                return BlocklistParseResult.Failure(BlocklistTransferErrorReason.MALFORMED_JSON)
            }
        val schemaVersion = root.optInt(KEY_SCHEMA_VERSION, -1)
        if (schemaVersion !in 1..CURRENT_SCHEMA_VERSION) {
            return if (root.has(KEY_SCHEMA_VERSION) && schemaVersion > CURRENT_SCHEMA_VERSION) {
                BlocklistParseResult.Failure(BlocklistTransferErrorReason.UNSUPPORTED_SCHEMA_VERSION)
            } else {
                BlocklistParseResult.Failure(BlocklistTransferErrorReason.MALFORMED_JSON)
            }
        }
        val rulesArray = root.optJSONArray(KEY_BLOCK_RULES)
        val trustedArray = root.optJSONArray(KEY_TRUSTED_SENDERS)
        if (rulesArray == null && trustedArray == null) {
            return BlocklistParseResult.Failure(BlocklistTransferErrorReason.MALFORMED_JSON)
        }
        val totalRows = (rulesArray?.length() ?: 0) + (trustedArray?.length() ?: 0)
        if (totalRows > maxRows) {
            return BlocklistParseResult.Failure(BlocklistTransferErrorReason.TOO_MANY_ROWS)
        }
        val accumulator = ImportParseAccumulator()
        if (rulesArray != null) {
            accumulator.addJsonRules(rulesArray)
        }
        if (trustedArray != null) {
            accumulator.addJsonTrustedSenders(trustedArray)
        }
        return BlocklistParseResult.Success(accumulator.build(BlocklistImportFormat.JSON))
    }
}

internal class ImportParseAccumulator {
    private val seenRuleKeys = HashSet<Pair<String, String>>()
    private val seenTrustedComparisonKeys = HashSet<String>()
    private val seenTrustedNormalizedAddresses = HashSet<String>()
    private val rules = mutableListOf<ImportedBlockRuleCandidate>()
    private val trustedSenders = mutableListOf<ImportedTrustedSenderCandidate>()
    var inFileDuplicateCount: Int = 0
    var skippedInvalidCount: Int = 0

    fun addJsonRules(rulesArray: JSONArray) {
        for (index in 0 until rulesArray.length()) {
            val obj = rulesArray.optJSONObject(index)
            if (obj == null) {
                skippedInvalidCount++
                continue
            }
            val rawType = obj.optString("ruleType", "").trim().uppercase(Locale.ROOT)
            val kind = BlockingRuleKind.fromStorageType(rawType)
            val rawPattern = obj.optString("pattern", "")
            val createdAt = obj.optLong("createdAtEpochMillis", -1L).takeIf { it > 0L }
            val isEnabled = obj.optBoolean(BlocklistTransferCodec.KEY_IS_ENABLED, true)
            val candidate = kind?.let { BlocklistTransferCodec.normalizeRule(it, rawPattern) }
            if (candidate == null) {
                skippedInvalidCount++
            } else {
                addRule(candidate.copy(createdAtEpochMillis = createdAt, isEnabled = isEnabled))
            }
        }
    }

    fun addJsonTrustedSenders(trustedArray: JSONArray) {
        for (index in 0 until trustedArray.length()) {
            val rawEntry = trustedArray.opt(index)
            val rawSender =
                when (rawEntry) {
                    is String -> rawEntry
                    is JSONObject -> rawEntry.optString("displayAddress", "")
                    else -> ""
                }
            val candidate = BlocklistTransferCodec.normalizeTrustedSender(rawSender)
            if (candidate == null) {
                skippedInvalidCount++
            } else {
                addTrustedSender(candidate)
            }
        }
    }

    fun addRule(candidate: ImportedBlockRuleCandidate) {
        if (seenRuleKeys.add(candidate.dedupKey)) {
            rules.add(candidate)
        } else {
            inFileDuplicateCount++
        }
    }

    fun addTrustedSender(candidate: ImportedTrustedSenderCandidate) {
        val isNewComparison = candidate.comparisonKey !in seenTrustedComparisonKeys
        val isNewNormalized = candidate.normalizedAddress !in seenTrustedNormalizedAddresses
        if (isNewComparison && isNewNormalized) {
            seenTrustedComparisonKeys.add(candidate.comparisonKey)
            seenTrustedNormalizedAddresses.add(candidate.normalizedAddress)
            trustedSenders.add(candidate)
        } else {
            inFileDuplicateCount++
        }
    }

    fun build(format: BlocklistImportFormat): ParsedBlocklistImport =
        ParsedBlocklistImport(
            format = format,
            rules = rules.toList(),
            trustedSenders = trustedSenders.toList(),
            inFileDuplicateCount = inFileDuplicateCount,
            skippedInvalidCount = skippedInvalidCount,
        )
}

private fun collectExistingRuleKeys(existingRules: List<BlockRuleItem>): Set<Pair<String, String>> =
    existingRules.mapNotNullTo(HashSet(existingRules.size)) { item ->
        val normalized =
            runCatching {
                BlocklistTransferCodec.normalizeRule(item.kind, item.pattern)?.normalizedPattern
            }.getOrNull()
        if (normalized != null) item.kind.storageType to normalized else null
    }

private fun collectExistingSenderDedupKeys(
    format: BlocklistImportFormat,
    existingRules: List<BlockRuleItem>,
): Set<String> {
    if (format != BlocklistImportFormat.SYSTEM_BLOCKLIST) return emptySet()
    return buildSet {
        for (item in existingRules) {
            if (item.kind == BlockingRuleKind.SENDER) {
                addAll(SystemBlocklistSyncHelper.extractSenderDedupKeys(item.pattern))
            }
        }
    }
}

private fun collectExistingTrustedKeys(existingTrustedSenders: List<String>): Pair<Set<String>, Set<String>> {
    val comparisonKeys = HashSet<String>(existingTrustedSenders.size)
    val normalizedAddresses = HashSet<String>(existingTrustedSenders.size)
    for (sender in existingTrustedSenders) {
        val compKey = TrustedSenderMatcher.normalizeComparisonKey(sender)
        if (compKey.isNotEmpty()) comparisonKeys.add(compKey)
        val normAddr = BlockRuleMatcher.normalizeTrustedSenderAddress(sender)
        if (normAddr.isNotEmpty()) normalizedAddresses.add(normAddr)
    }
    return comparisonKeys to normalizedAddresses
}

private fun isDuplicatePreviewRule(
    format: BlocklistImportFormat,
    rule: ImportedBlockRuleCandidate,
    existingRuleKeys: Set<Pair<String, String>>,
    existingSenderDedupKeys: Set<String>,
): Boolean =
    rule.dedupKey in existingRuleKeys ||
        (
            format == BlocklistImportFormat.SYSTEM_BLOCKLIST &&
                rule.kind == BlockingRuleKind.SENDER &&
                SystemBlocklistSyncHelper
                    .extractSenderDedupKeys(rule.displayPattern)
                    .any { it in existingSenderDedupKeys }
        )
