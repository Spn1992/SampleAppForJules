package com.mysmsapp.privatesms.feature.blocking

import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.SystemBlockedNumberEntry
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistUnavailableReason

sealed interface SystemBlocklistReconcileResult {
    data class Success(
        val importedCount: Int,
        val duplicateCount: Int,
        val skippedInvalidCount: Int,
        val pushedCount: Int = 0,
        val pushFailedCount: Int = 0,
        val pushFailureReason: SystemBlocklistUnavailableReason? = null,
    ) : SystemBlocklistReconcileResult

    data class Unavailable(
        val reason: SystemBlocklistUnavailableReason,
    ) : SystemBlocklistReconcileResult
}

data class SystemSyncIssueEvent(
    val version: Long,
    val reason: SystemBlocklistUnavailableReason,
)

/**
 * Pure offline helper for normalizing, filtering, and deduplicating numeric phone numbers
 * between local `block_rules` (`SENDER`) and Android's `BlockedNumberContract`.
 *
 * Strictly privacy-safe: never logs raw phone numbers.
 */
internal object SystemBlocklistSyncHelper {
    private const val ALLOWED_PHONE_SYMBOLS = "+-() ./\t\u00A0"

    /**
     * Returns true only for numeric phone-number sender patterns eligible for Android's
     * `BlockedNumberContract`. Rejects alphanumeric headers, keywords, wildcards, regexes,
     * and non-phone strings.
     */
    fun isNumericSyncableSender(rawPattern: String): Boolean {
        val trimmed = rawPattern.trim()
        if (trimmed.isEmpty()) return false
        var hasDigit = false
        for (ch in trimmed) {
            when {
                ch.isDigit() -> hasDigit = true
                ch.isLetter() -> return false
                ch in ALLOWED_PHONE_SYMBOLS -> Unit
                else -> return false
            }
        }
        return hasDigit && BlockRuleMatcher.extractDigits(trimmed).isNotEmpty()
    }

    /**
     * Computes all deduplication keys for a sender pattern: both its compact `BlockRuleMatcher`
     * normalized pattern and its canonical `SenderAddressNormalizer` E.164 key.
     */
    fun extractSenderDedupKeys(rawPattern: String): Set<String> {
        val trimmed = rawPattern.trim()
        if (trimmed.isEmpty()) return emptySet()
        val keys = LinkedHashSet<String>(3)
        val cleaned =
            if (trimmed.none { it.isLetter() }) {
                trimmed.replace("(", "").replace(")", "")
            } else {
                trimmed
            }
        val normalized = BlockRuleMatcher.normalizePattern(BlockRuleType.SENDER, cleaned)
        if (normalized.isNotEmpty()) {
            keys.add(normalized)
        }
        val canonical = SenderAddressNormalizer.DEFAULT.normalize(trimmed)
        if (canonical.isNotEmpty()) {
            keys.add(canonical)
        }
        return keys
    }

    /**
     * Computes deduplication keys from both `COLUMN_E164_NUMBER` and `COLUMN_ORIGINAL_NUMBER`
     * so local and international formats map to the same key space.
     */
    fun extractEntryDedupKeys(entry: SystemBlockedNumberEntry): Set<String> {
        val keys = LinkedHashSet<String>(4)
        entry.e164Number?.let { keys.addAll(extractSenderDedupKeys(it)) }
        keys.addAll(extractSenderDedupKeys(entry.originalNumber))
        return keys
    }

    /**
     * Selects the preferred numeric representation for storing a system blocked number as a
     * local `SENDER` rule, preferring E.164 when available and numeric.
     */
    fun selectPreferredNumericNumber(entry: SystemBlockedNumberEntry): String? {
        val e164 = entry.e164Number?.trim().orEmpty()
        if (isNumericSyncableSender(e164)) {
            return e164
        }
        val original = entry.originalNumber.trim()
        if (isNumericSyncableSender(original)) {
            return original
        }
        return null
    }

    /**
     * Converts Android `BlockedNumberContract` entries into a [ParsedBlocklistImport] suitable
     * for [BlocklistTransferCodec.computePreview] and [BlocklistImportApplier].
     */
    fun toParsedBlocklistImport(entries: List<SystemBlockedNumberEntry>): ParsedBlocklistImport {
        val seenKeys = HashSet<String>(entries.size * 2)
        val rules = mutableListOf<ImportedBlockRuleCandidate>()
        var duplicateCount = 0
        var skippedInvalidCount = 0

        for (entry in entries) {
            val preferred = selectPreferredNumericNumber(entry)
            if (preferred == null) {
                skippedInvalidCount++
                continue
            }
            val candidate = BlocklistTransferCodec.normalizeRule(BlockingRuleKind.SENDER, preferred)
            if (candidate == null) {
                skippedInvalidCount++
                continue
            }
            val entryKeys = extractEntryDedupKeys(entry) + extractSenderDedupKeys(candidate.normalizedPattern)
            if (entryKeys.any { it in seenKeys }) {
                duplicateCount++
                continue
            }
            seenKeys.addAll(entryKeys)
            rules.add(candidate.copy(isEnabled = true))
        }

        return ParsedBlocklistImport(
            format = BlocklistImportFormat.SYSTEM_BLOCKLIST,
            rules = rules,
            trustedSenders = emptyList(),
            inFileDuplicateCount = duplicateCount,
            skippedInvalidCount = skippedInvalidCount,
        )
    }

    /**
     * Filters [entries] to those not already present in [existingSenderDedupKeys], returning
     * newly importable [ImportedBlockRuleCandidate] items along with duplicate and invalid counts.
     */
    fun filterNewImportCandidates(
        entries: List<SystemBlockedNumberEntry>,
        existingSenderDedupKeys: Set<String>,
    ): Triple<List<ImportedBlockRuleCandidate>, Int, Int> {
        val seenKeys = HashSet<String>(existingSenderDedupKeys)
        val newCandidates = mutableListOf<ImportedBlockRuleCandidate>()
        var duplicateCount = 0
        var skippedInvalidCount = 0

        for (entry in entries) {
            val preferred = selectPreferredNumericNumber(entry)
            if (preferred == null) {
                skippedInvalidCount++
                continue
            }
            val candidate = BlocklistTransferCodec.normalizeRule(BlockingRuleKind.SENDER, preferred)
            if (candidate == null) {
                skippedInvalidCount++
                continue
            }
            val entryKeys = extractEntryDedupKeys(entry) + extractSenderDedupKeys(candidate.normalizedPattern)
            if (entryKeys.any { it in seenKeys }) {
                duplicateCount++
                continue
            }
            seenKeys.addAll(entryKeys)
            newCandidates.add(candidate.copy(isEnabled = true))
        }

        return Triple(newCandidates, duplicateCount, skippedInvalidCount)
    }

    /**
     * Returns local numeric sender patterns from [enabledLocalNumericPatterns] that are not yet
     * covered by [systemEntries], deduplicating by normalized/E.164 keys so each unique phone
     * number is pushed at most once.
     */
    fun filterMissingLocalNumbersToPush(
        enabledLocalNumericPatterns: List<String>,
        systemEntries: List<SystemBlockedNumberEntry>,
    ): List<String> {
        val coveredKeys = HashSet<String>(systemEntries.size * 2)
        for (entry in systemEntries) {
            coveredKeys.addAll(extractEntryDedupKeys(entry))
        }
        val toPush = mutableListOf<String>()
        for (rawPattern in enabledLocalNumericPatterns) {
            if (!isNumericSyncableSender(rawPattern)) continue
            val keys = extractSenderDedupKeys(rawPattern)
            if (keys.isEmpty() || keys.any { it in coveredKeys }) continue
            coveredKeys.addAll(keys)
            toPush.add(rawPattern)
        }
        return toPush
    }
}
