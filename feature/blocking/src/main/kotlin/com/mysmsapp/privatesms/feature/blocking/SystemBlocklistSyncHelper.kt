package com.mysmsapp.privatesms.feature.blocking

import com.mysmsapp.privatesms.core.telephony.SystemBlockedNumberEntry
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistSyncCoordinator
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
 * Delegates shared numeric eligibility, deduplication key extraction, and push filtering to
 * [SystemBlocklistSyncCoordinator]. Strictly privacy-safe: never logs raw phone numbers.
 */
internal object SystemBlocklistSyncHelper {
    fun isNumericSyncableSender(rawPattern: String): Boolean = SystemBlocklistSyncCoordinator.isNumericSyncableSender(rawPattern)

    fun extractSenderDedupKeys(rawPattern: String): Set<String> = SystemBlocklistSyncCoordinator.extractSenderDedupKeys(rawPattern)

    fun extractEntryDedupKeys(entry: SystemBlockedNumberEntry): Set<String> = SystemBlocklistSyncCoordinator.extractEntryDedupKeys(entry)

    fun selectPreferredNumericNumber(entry: SystemBlockedNumberEntry): String? =
        SystemBlocklistSyncCoordinator.selectPreferredNumericNumber(entry)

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

    fun filterMissingLocalNumbersToPush(
        enabledLocalNumericPatterns: List<String>,
        systemEntries: List<SystemBlockedNumberEntry>,
    ): List<String> =
        SystemBlocklistSyncCoordinator.filterMissingLocalNumbersToPush(
            enabledLocalNumericPatterns = enabledLocalNumericPatterns,
            systemEntries = systemEntries,
        )
}
