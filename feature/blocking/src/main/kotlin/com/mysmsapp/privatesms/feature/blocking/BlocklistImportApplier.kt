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
) {
    suspend fun apply(
        parsed: ParsedBlocklistImport,
        mode: BlocklistImportMode,
        nowEpochMillis: Long,
    ): BlocklistImportApplyResult =
        when (mode) {
            BlocklistImportMode.MERGE -> applyMerge(parsed, nowEpochMillis)
            BlocklistImportMode.REPLACE -> applyReplace(parsed, nowEpochMillis)
        }

    private suspend fun applyMerge(
        parsed: ParsedBlocklistImport,
        nowEpochMillis: Long,
    ): BlocklistImportApplyResult {
        var appliedRules = 0
        var existingDuplicateRules = 0
        var appliedTrusted = 0
        var insertedRuleIds: List<String> = emptyList()
        val executeMerge: suspend () -> Unit = {
            val existingRules = blockRuleDao.getAllRules()
            val (newRuleEntities, duplicateCount) =
                selectNewMergeEntities(parsed, existingRules, nowEpochMillis)
            existingDuplicateRules = duplicateCount
            if (newRuleEntities.isNotEmpty()) {
                blockRuleDao.upsertRules(newRuleEntities)
            }
            appliedRules = newRuleEntities.size
            insertedRuleIds = newRuleEntities.map { it.ruleId }
            appliedTrusted =
                trustedSenderStore.mergeTrustedSenders(
                    senders = parsed.trustedSenders.map { it.displayAddress },
                    nowEpochMillis = nowEpochMillis,
                )
        }
        val db = database
        if (db != null) {
            db.withTransaction { executeMerge() }
        } else {
            executeMerge()
        }
        val existingDuplicateTrusted = (parsed.trustedSenders.size - appliedTrusted).coerceAtLeast(0)
        return BlocklistImportApplyResult(
            mode = BlocklistImportMode.MERGE,
            appliedRulesCount = appliedRules,
            appliedTrustedSendersCount = appliedTrusted,
            duplicateCount = parsed.inFileDuplicateCount + existingDuplicateRules + existingDuplicateTrusted,
            skippedInvalidCount = parsed.skippedInvalidCount,
            insertedRuleIds = insertedRuleIds,
        )
    }

    private fun selectNewMergeEntities(
        parsed: ParsedBlocklistImport,
        existingRules: List<BlockRuleEntity>,
        nowEpochMillis: Long,
    ): Pair<List<BlockRuleEntity>, Int> {
        val existingKeys = existingRules.mapTo(HashSet(existingRules.size)) { it.ruleType to it.normalizedPattern }
        val existingSenderDedupKeys = collectMergeSenderDedupKeys(parsed.format, existingRules)
        val newRuleEntities = mutableListOf<BlockRuleEntity>()
        var duplicateCount = 0
        for (candidate in parsed.rules) {
            val candidateSenderKeys =
                if (existingSenderDedupKeys != null && candidate.kind == BlockingRuleKind.SENDER) {
                    SystemBlocklistSyncCoordinator.extractSenderDedupKeys(candidate.displayPattern)
                } else {
                    emptySet()
                }
            val isDuplicate =
                candidate.dedupKey in existingKeys ||
                    (existingSenderDedupKeys != null && candidateSenderKeys.any { it in existingSenderDedupKeys })
            if (isDuplicate) {
                duplicateCount++
            } else {
                existingKeys.add(candidate.dedupKey)
                existingSenderDedupKeys?.addAll(candidateSenderKeys)
                newRuleEntities.add(candidate.toEntity(nowEpochMillis))
            }
        }
        return newRuleEntities to duplicateCount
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
        val newRuleEntities = parsed.rules.map { it.toEntity(nowEpochMillis) }
        val newTrustedDisplays = parsed.trustedSenders.map { it.displayAddress }
        val db = database
        val appliedTrusted =
            if (db != null) {
                db.withTransaction {
                    executeReplaceWrites(newRuleEntities, newTrustedDisplays, nowEpochMillis)
                }
            } else {
                applyReplaceWithoutRoomTransaction(newRuleEntities, newTrustedDisplays, nowEpochMillis)
            }
        return BlocklistImportApplyResult(
            mode = BlocklistImportMode.REPLACE,
            appliedRulesCount = newRuleEntities.size,
            appliedTrustedSendersCount = appliedTrusted,
            duplicateCount = parsed.inFileDuplicateCount,
            skippedInvalidCount = parsed.skippedInvalidCount,
            insertedRuleIds = newRuleEntities.map { it.ruleId },
        )
    }

    private suspend fun executeReplaceWrites(
        newRuleEntities: List<BlockRuleEntity>,
        newTrustedDisplays: List<String>,
        nowEpochMillis: Long,
    ): Int {
        val existingIds = blockRuleDao.getAllRules().map { it.ruleId }
        if (existingIds.isNotEmpty()) {
            blockRuleDao.deleteRulesByIds(existingIds)
        }
        if (newRuleEntities.isNotEmpty()) {
            blockRuleDao.upsertRules(newRuleEntities)
        }
        return trustedSenderStore.replaceTrustedSenders(newTrustedDisplays, nowEpochMillis)
    }

    private suspend fun applyReplaceWithoutRoomTransaction(
        newRuleEntities: List<BlockRuleEntity>,
        newTrustedDisplays: List<String>,
        nowEpochMillis: Long,
    ): Int {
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
}
