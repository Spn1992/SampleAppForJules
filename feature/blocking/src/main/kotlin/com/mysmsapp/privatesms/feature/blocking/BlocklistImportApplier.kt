package com.mysmsapp.privatesms.feature.blocking

import androidx.room.withTransaction
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistSyncCoordinator
import java.util.UUID

internal class BlocklistImportApplier(
    private val blockRuleDao: BlockRuleDao,
    private val trustedSenderStore: TrustedSenderAllowlistStore,
    private val database: PrivateSmsDatabase?,
    private val visibility: BlockingVaultVisibility = BlockingVaultVisibility.Unrestricted,
) {
    suspend fun apply(
        parsed: ParsedBlocklistImport,
        mode: BlocklistImportMode,
        nowEpochMillis: Long,
        reEnableDisabledDuplicates: Boolean = false,
    ): BlocklistImportApplyResult =
        when (mode) {
            BlocklistImportMode.MERGE -> applyMerge(parsed, nowEpochMillis, reEnableDisabledDuplicates)
            BlocklistImportMode.REPLACE -> applyReplace(parsed, nowEpochMillis)
        }

    private data class MergeWriteOutcome(
        val appliedRules: Int,
        val existingDuplicateRules: Int,
        val appliedTrusted: Int,
        val insertedRuleIds: List<String>,
        val reEnabledRuleIds: List<String>,
    )

    private suspend fun applyMerge(
        parsed: ParsedBlocklistImport,
        nowEpochMillis: Long,
        reEnableDisabledDuplicates: Boolean,
    ): BlocklistImportApplyResult {
        val allowedRules = parsed.rules.filter { BlockingVaultPolicy.isIncomingRuleAllowed(it, visibility) }
        val allowedTrusted =
            parsed.trustedSenders.filter { BlockingVaultPolicy.isIncomingTrustedSenderAllowed(it, visibility) }
        val filteredParsed = parsed.copy(rules = allowedRules, trustedSenders = allowedTrusted)
        val db = database
        val outcome =
            if (db != null) {
                db.withTransaction {
                    executeMergeWrites(filteredParsed, allowedTrusted, nowEpochMillis, reEnableDisabledDuplicates)
                }
            } else {
                executeMergeWrites(filteredParsed, allowedTrusted, nowEpochMillis, reEnableDisabledDuplicates)
            }
        val existingDuplicateTrusted = (allowedTrusted.size - outcome.appliedTrusted).coerceAtLeast(0)
        return BlocklistImportApplyResult(
            mode = BlocklistImportMode.MERGE,
            appliedRulesCount = outcome.appliedRules,
            appliedTrustedSendersCount = outcome.appliedTrusted,
            duplicateCount = parsed.inFileDuplicateCount + outcome.existingDuplicateRules + existingDuplicateTrusted,
            skippedInvalidCount = parsed.skippedInvalidCount,
            insertedRuleIds = outcome.insertedRuleIds,
            reEnabledRuleIds = outcome.reEnabledRuleIds,
        )
    }

    private suspend fun executeMergeWrites(
        filteredParsed: ParsedBlocklistImport,
        allowedTrusted: List<ImportedTrustedSenderCandidate>,
        nowEpochMillis: Long,
        reEnableDisabledDuplicates: Boolean,
    ): MergeWriteOutcome {
        val allExistingRules = blockRuleDao.getAllRules()
        val (visibleExistingRules, hiddenExistingRules) =
            allExistingRules.partition { BlockingVaultPolicy.isBlockRuleEntityVisible(it, visibility) }
        val hiddenRuleKeys = hiddenExistingRules.mapTo(HashSet()) { it.ruleType to it.normalizedPattern }
        val selection =
            selectNewMergeEntities(
                parsed = filteredParsed,
                existingRules = visibleExistingRules,
                hiddenRuleKeys = hiddenRuleKeys,
                nowEpochMillis = nowEpochMillis,
                reEnableDisabledDuplicates = reEnableDisabledDuplicates,
            )
        if (selection.newRuleEntities.isNotEmpty()) {
            blockRuleDao.upsertRules(selection.newRuleEntities)
        }
        if (selection.reEnabledRuleIds.isNotEmpty()) {
            blockRuleDao.updateRulesEnabled(
                ruleIds = selection.reEnabledRuleIds,
                isEnabled = true,
                updatedAtEpochMillis = nowEpochMillis,
            )
        }
        val appliedTrusted = mergeAllowedTrustedSenders(allowedTrusted, nowEpochMillis)
        return MergeWriteOutcome(
            appliedRules = selection.newRuleEntities.size,
            existingDuplicateRules = selection.duplicateCount,
            appliedTrusted = appliedTrusted,
            insertedRuleIds = selection.newRuleEntities.map { it.ruleId },
            reEnabledRuleIds = selection.reEnabledRuleIds,
        )
    }

    private suspend fun mergeAllowedTrustedSenders(
        allowedTrusted: List<ImportedTrustedSenderCandidate>,
        nowEpochMillis: Long,
    ): Int {
        if (allowedTrusted.isEmpty()) return 0
        val restricted = visibility != BlockingVaultVisibility.Unrestricted
        return trustedSenderStore.mergeTrustedSenders(
            senders = allowedTrusted.map { it.displayAddress },
            nowEpochMillis = nowEpochMillis,
            existingEntityFilter =
                if (restricted) {
                    { entity -> BlockingVaultPolicy.isTrustedSenderEntityVisible(entity, visibility) }
                } else {
                    null
                },
            existingLegacyFilter =
                if (restricted) {
                    { display -> BlockingVaultPolicy.isTrustedSenderDisplayVisible(display, visibility) }
                } else {
                    null
                },
        )
    }

    private data class MergeRuleSelection(
        val newRuleEntities: List<BlockRuleEntity>,
        val reEnabledRuleIds: List<String>,
        val duplicateCount: Int,
    )

    private fun selectNewMergeEntities(
        parsed: ParsedBlocklistImport,
        existingRules: List<BlockRuleEntity>,
        hiddenRuleKeys: Set<Pair<String, String>>,
        nowEpochMillis: Long,
        reEnableDisabledDuplicates: Boolean,
    ): MergeRuleSelection {
        val existingByKey = HashMap<Pair<String, String>, MutableList<BlockRuleEntity>>(existingRules.size)
        for (rule in existingRules) {
            existingByKey.getOrPut(rule.ruleType to rule.normalizedPattern) { mutableListOf() }.add(rule)
        }
        val existingSenderDedupKeys = collectMergeSenderDedupKeys(parsed.format, existingRules)
        val newRuleEntities = mutableListOf<BlockRuleEntity>()
        val reEnabledRuleIds = LinkedHashSet<String>()
        var duplicateCount = 0
        for (candidate in parsed.rules) {
            if (candidate.dedupKey in hiddenRuleKeys) {
                continue
            }
            val candidateSenderKeys =
                if (existingSenderDedupKeys != null && candidate.kind == BlockingRuleKind.SENDER) {
                    SystemBlocklistSyncCoordinator.extractSenderDedupKeys(candidate.displayPattern)
                } else {
                    emptySet()
                }
            val matchingExisting = existingByKey[candidate.dedupKey]
            val matchesSenderDedup =
                existingSenderDedupKeys != null && candidateSenderKeys.any { it in existingSenderDedupKeys }
            if (matchingExisting != null || matchesSenderDedup) {
                val disabledRuleId =
                    findDisabledDuplicateToReEnable(
                        matchingExisting = matchingExisting,
                        candidateEnabled = candidate.isEnabled,
                        reEnableDisabledDuplicates = reEnableDisabledDuplicates,
                    )
                if (disabledRuleId != null) {
                    reEnabledRuleIds.add(disabledRuleId)
                } else {
                    duplicateCount++
                }
            } else {
                val entity = candidate.toEntity(nowEpochMillis)
                existingByKey.getOrPut(candidate.dedupKey) { mutableListOf() }.add(entity)
                existingSenderDedupKeys?.addAll(candidateSenderKeys)
                newRuleEntities.add(entity)
            }
        }
        return MergeRuleSelection(
            newRuleEntities = newRuleEntities,
            reEnabledRuleIds = reEnabledRuleIds.toList(),
            duplicateCount = duplicateCount,
        )
    }

    private fun findDisabledDuplicateToReEnable(
        matchingExisting: List<BlockRuleEntity>?,
        candidateEnabled: Boolean,
        reEnableDisabledDuplicates: Boolean,
    ): String? {
        if (!reEnableDisabledDuplicates || !candidateEnabled || matchingExisting == null) return null
        if (matchingExisting.any { it.isEnabled }) return null
        return matchingExisting.firstOrNull { !it.isEnabled }?.ruleId
    }

    private fun collectMergeSenderDedupKeys(
        format: BlocklistImportFormat,
        existingRules: List<BlockRuleEntity>,
    ): HashSet<String>? {
        if (format != BlocklistImportFormat.SYSTEM_BLOCKLIST) return null
        val keys = HashSet<String>()
        for (rule in existingRules) {
            if (rule.ruleType == BlockingRuleKind.SENDER.storageType) {
                keys.addAll(SystemBlocklistSyncCoordinator.extractSenderDedupKeys(rule.pattern))
                keys.addAll(SystemBlocklistSyncCoordinator.extractSenderDedupKeys(rule.normalizedPattern))
            }
        }
        return keys
    }

    private suspend fun applyReplace(
        parsed: ParsedBlocklistImport,
        nowEpochMillis: Long,
    ): BlocklistImportApplyResult {
        check(visibility != BlockingVaultVisibility.FailClosed) {
            "Cannot apply destructive replace import while Private Vault membership is unavailable."
        }
        val allowedRules = parsed.rules.filter { BlockingVaultPolicy.isIncomingRuleAllowed(it, visibility) }
        val allowedTrusted =
            parsed.trustedSenders.filter { BlockingVaultPolicy.isIncomingTrustedSenderAllowed(it, visibility) }
        val newRuleEntities = allowedRules.map { it.toEntity(nowEpochMillis) }
        val newTrustedDisplays = allowedTrusted.map { it.displayAddress }
        val db = database
        val outcome =
            if (db != null) {
                db.withTransaction {
                    executeReplaceWrites(newRuleEntities, newTrustedDisplays, nowEpochMillis)
                }
            } else {
                applyReplaceWithoutRoomTransaction(newRuleEntities, newTrustedDisplays, nowEpochMillis)
            }
        return BlocklistImportApplyResult(
            mode = BlocklistImportMode.REPLACE,
            appliedRulesCount = outcome.insertedRuleIds.size,
            appliedTrustedSendersCount = outcome.appliedTrustedCount,
            duplicateCount = parsed.inFileDuplicateCount,
            skippedInvalidCount = parsed.skippedInvalidCount,
            insertedRuleIds = outcome.insertedRuleIds,
        )
    }

    private data class ReplaceWriteOutcome(
        val insertedRuleIds: List<String>,
        val appliedTrustedCount: Int,
    )

    private suspend fun executeReplaceWrites(
        newRuleEntities: List<BlockRuleEntity>,
        newTrustedDisplays: List<String>,
        nowEpochMillis: Long,
    ): ReplaceWriteOutcome {
        val existingRules = blockRuleDao.getAllRules()
        val (visibleRules, preservedRules) =
            existingRules.partition { BlockingVaultPolicy.isBlockRuleEntityVisible(it, visibility) }
        val deletableIds = visibleRules.map { it.ruleId }
        val preservedRuleKeys = preservedRules.mapTo(HashSet(preservedRules.size)) { it.ruleType to it.normalizedPattern }
        val safeNewRules = newRuleEntities.filterNot { (it.ruleType to it.normalizedPattern) in preservedRuleKeys }
        if (deletableIds.isNotEmpty()) {
            blockRuleDao.deleteRulesByIds(deletableIds)
        }
        if (safeNewRules.isNotEmpty()) {
            blockRuleDao.upsertRules(safeNewRules)
        }
        val appliedTrusted =
            trustedSenderStore.replaceTrustedSenders(
                senders = newTrustedDisplays,
                nowEpochMillis = nowEpochMillis,
                preserveExistingEntity =
                    if (visibility == BlockingVaultVisibility.Unrestricted) {
                        null
                    } else {
                        { entity -> !BlockingVaultPolicy.isTrustedSenderEntityVisible(entity, visibility) }
                    },
                preserveExistingLegacyDisplay =
                    if (visibility == BlockingVaultVisibility.Unrestricted) {
                        null
                    } else {
                        { display -> !BlockingVaultPolicy.isTrustedSenderDisplayVisible(display, visibility) }
                    },
            )
        return ReplaceWriteOutcome(
            insertedRuleIds = safeNewRules.map { it.ruleId },
            appliedTrustedCount = appliedTrusted,
        )
    }

    private suspend fun applyReplaceWithoutRoomTransaction(
        newRuleEntities: List<BlockRuleEntity>,
        newTrustedDisplays: List<String>,
        nowEpochMillis: Long,
    ): ReplaceWriteOutcome {
        val previousRules = blockRuleDao.getAllRules()
        val previousTrusted = trustedSenderStore.getTrustedSenders()
        return runCatching {
            executeReplaceWrites(newRuleEntities, newTrustedDisplays, nowEpochMillis)
        }.getOrElse { error ->
            runCatching {
                val currentIds = blockRuleDao.getAllRules().map { it.ruleId }
                if (currentIds.isNotEmpty()) {
                    blockRuleDao.deleteRulesByIds(currentIds)
                }
                if (previousRules.isNotEmpty()) {
                    blockRuleDao.upsertRules(previousRules)
                }
                trustedSenderStore.replaceTrustedSenders(previousTrusted, nowEpochMillis)
            }
            throw error
        }
    }
}

private fun ImportedBlockRuleCandidate.toEntity(nowEpochMillis: Long): BlockRuleEntity {
    val createdAt = createdAtEpochMillis?.takeIf { it > 0L } ?: nowEpochMillis
    return BlockRuleEntity(
        ruleId = UUID.randomUUID().toString(),
        ruleType = kind.storageType,
        pattern = displayPattern,
        normalizedPattern = normalizedPattern,
        createdAtEpochMillis = createdAt,
        updatedAtEpochMillis = nowEpochMillis,
        isEnabled = isEnabled,
    )
}
