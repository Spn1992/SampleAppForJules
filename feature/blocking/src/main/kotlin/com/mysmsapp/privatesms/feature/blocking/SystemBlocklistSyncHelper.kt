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
 * Pure offline adapter for converting Android `BlockedNumberContract` entries into
 * `:feature:blocking` import candidates ([ParsedBlocklistImport] and [ImportedBlockRuleCandidate]).
 *
 * Delegates shared numeric eligibility and deduplication key extraction to
 * [SystemBlocklistSyncCoordinator]. Strictly privacy-safe: never logs raw phone numbers.
 */
internal object SystemBlocklistSyncHelper {
    /**
     * Converts Android `BlockedNumberContract` entries into a [ParsedBlocklistImport] suitable
     * for [BlocklistTransferCodec.computePreview] and [BlocklistImportApplier].
     */
    fun toParsedBlocklistImport(entries: List<SystemBlockedNumberEntry>): ParsedBlocklistImport {
        val (rules, duplicateCount, skippedInvalidCount) =
            filterNewImportCandidates(
                entries = entries,
                existingSenderDedupKeys = emptySet(),
            )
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
        val seenKeys = HashSet<String>(existingSenderDedupKeys.size + entries.size * 2)
        seenKeys.addAll(existingSenderDedupKeys)
        val newCandidates = mutableListOf<ImportedBlockRuleCandidate>()
        var duplicateCount = 0
        var skippedInvalidCount = 0

        for (entry in entries) {
            val preferred = SystemBlocklistSyncCoordinator.selectPreferredNumericNumber(entry)
            if (preferred == null) {
                skippedInvalidCount++
                continue
            }
            val candidate = BlocklistTransferCodec.normalizeRule(BlockingRuleKind.SENDER, preferred)
            if (candidate == null) {
                skippedInvalidCount++
                continue
            }
            val entryKeys =
                SystemBlocklistSyncCoordinator.extractEntryDedupKeys(entry) +
                    SystemBlocklistSyncCoordinator.extractSenderDedupKeys(candidate.normalizedPattern)
            if (entryKeys.any { it in seenKeys }) {
                duplicateCount++
                continue
            }
            seenKeys.addAll(entryKeys)
            newCandidates.add(candidate.copy(isEnabled = true))
        }

        return Triple(newCandidates, duplicateCount, skippedInvalidCount)
    }
}
