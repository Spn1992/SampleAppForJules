package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleValidator
import com.mysmsapp.privatesms.core.database.CustomFolderEntity
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.PromoOptOutStore
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeMetadataKeys

internal object SettingsAndRulesTransferMerger {
    private const val DB_BATCH_SIZE: Int = 100

    suspend fun mergeAppMetadataSettings(
        db: PrivateSmsDatabase,
        entries: Map<String, String>,
        visibility: TransferVaultVisibility = TransferVaultVisibility.Unrestricted,
    ): Int {
        if (entries.isEmpty()) return 0
        val now = System.currentTimeMillis()
        val dao = db.appMetadataDao()
        val existingByKey = dao.getByKeys(entries.keys.toList()).associateBy { it.metadataKey }
        val resolvedEntries =
            filterAndMergeAppMetadataEntries(
                entries = entries,
                existingByKey = existingByKey,
                visibility = visibility,
            )
        if (resolvedEntries.isEmpty()) return 0
        val entities =
            resolvedEntries.map { (key, value) ->
                AppMetadataEntity(
                    metadataKey = key,
                    metadataValue = value,
                    createdAtEpochMillis = existingByKey[key]?.createdAtEpochMillis ?: now,
                    updatedAtEpochMillis = now,
                )
            }
        for (chunk in entities.chunked(DB_BATCH_SIZE)) {
            dao.upsertAll(chunk)
        }
        if (resolvedEntries.keys.any { it.startsWith(PromoOptOutStore.KEY_PREFIX) }) {
            PromoOptOutStore.invalidateAllCaches()
        }
        return entities.size
    }

    private fun filterAndMergeAppMetadataEntries(
        entries: Map<String, String>,
        existingByKey: Map<String, AppMetadataEntity>,
        visibility: TransferVaultVisibility,
    ): Map<String, String> {
        if (visibility == TransferVaultVisibility.Unrestricted) return entries
        val resolved = LinkedHashMap<String, String>(entries.size)
        for ((key, value) in entries) {
            val resolvedValue =
                resolveMetadataEntryForVisibility(
                    key = key,
                    value = value,
                    existingValue = existingByKey[key]?.metadataValue,
                    visibility = visibility,
                )
            if (resolvedValue != null) {
                resolved[key] = resolvedValue
            }
        }
        return resolved
    }

    private fun resolveMetadataEntryForVisibility(
        key: String,
        value: String,
        existingValue: String?,
        visibility: TransferVaultVisibility,
    ): String? =
        when (visibility) {
            TransferVaultVisibility.Unrestricted -> value
            TransferVaultVisibility.FailClosed ->
                if (key.startsWith(BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX) ||
                    key == AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS
                ) {
                    null
                } else {
                    value
                }
            is TransferVaultVisibility.Filtered ->
                when {
                    key.startsWith(BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX) ->
                        value.takeUnless {
                            SettingsAndRulesTransferVaultPolicy.isPromoOptOutVaulted(
                                key = key,
                                value = it,
                                snapshot = visibility.snapshot,
                            )
                        }
                    key == AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS ->
                        SettingsAndRulesTransferVaultPolicy.mergeAwayModeExclusionsForImport(
                            existingValue = existingValue,
                            incomingValue = value,
                            snapshot = visibility.snapshot,
                        )
                    else -> value
                }
        }

    suspend fun mergeCustomFolders(
        db: PrivateSmsDatabase,
        folders: List<CustomFolderBackupRecord>,
    ): Int {
        if (folders.isEmpty()) return 0
        val dao = db.customFolderDao()
        val existing = dao.getAllFolders()
        val existingByNormalized = existing.associateBy { it.normalizedName }
        val existingById = existing.associateBy { it.folderId }
        val toUpsert =
            folders.mapNotNull { record ->
                val match = existingByNormalized[record.normalizedName] ?: existingById[record.folderId]
                if (match != null && match.updatedAtEpochMillis > record.updatedAtEpochMillis) {
                    null
                } else {
                    CustomFolderEntity(
                        folderId = match?.folderId ?: record.folderId,
                        displayName = record.displayName,
                        normalizedName = record.normalizedName,
                        createdAtEpochMillis = match?.createdAtEpochMillis ?: record.createdAtEpochMillis,
                        updatedAtEpochMillis = record.updatedAtEpochMillis,
                        iconKey = record.iconKey,
                        accentColorKey = record.accentColorKey,
                        sortOrder = record.sortOrder,
                    )
                }
            }
        for (chunk in toUpsert.chunked(DB_BATCH_SIZE)) {
            dao.upsertFoldersInTransaction(chunk)
        }
        return toUpsert.size
    }

    suspend fun mergeSenderRules(
        db: PrivateSmsDatabase,
        rules: List<ScopedSenderRuleBackupRecord>,
        visibility: TransferVaultVisibility = TransferVaultVisibility.Unrestricted,
    ): Int {
        if (rules.isEmpty() || visibility == TransferVaultVisibility.FailClosed) return 0
        val dao = db.scopedMoveRuleDao()
        val existing = dao.getAllRules()
        val existingByComposite = existing.associateBy { it.scopedCompositeKey }
        val existingById = existing.associateBy { it.ruleId }
        val snapshot = (visibility as? TransferVaultVisibility.Filtered)?.snapshot
        val toUpsert =
            rules.mapNotNull { rule ->
                buildMergedSenderRuleEntity(
                    rule = rule,
                    existingByComposite = existingByComposite,
                    existingById = existingById,
                    snapshot = snapshot,
                )
            }
        for (chunk in toUpsert.chunked(DB_BATCH_SIZE)) {
            dao.upsertRulesInTransaction(chunk)
        }
        return toUpsert.size
    }

    suspend fun mergeKeywordSortingRules(
        db: PrivateSmsDatabase,
        rules: List<KeywordSortingRuleBackupRecord>,
    ): Int {
        if (rules.isEmpty()) return 0
        val dao = db.keywordSortingRuleDao()
        val existingById = dao.getAllSnapshot().associateBy { it.ruleId }
        val toUpsert =
            rules.mapNotNull { record ->
                val match = existingById[record.ruleId]
                if (match != null && match.updatedAtEpochMs > record.updatedAtEpochMs) {
                    null
                } else {
                    KeywordSortingRuleEntity(
                        ruleId = record.ruleId,
                        keyword = record.keyword,
                        targetCategory = record.targetCategory,
                        customFolderName = record.customFolderName,
                        matchMode = record.matchMode,
                        isEnabled = record.isEnabled,
                        priority = record.priority,
                        createdAtEpochMs = match?.createdAtEpochMs ?: record.createdAtEpochMs,
                        updatedAtEpochMs = record.updatedAtEpochMs,
                    )
                }
            }
        for (chunk in toUpsert.chunked(DB_BATCH_SIZE)) {
            dao.upsertAll(chunk)
        }
        return toUpsert.size
    }

    @Suppress("ReturnCount")
    suspend fun mergeBlockRules(
        db: PrivateSmsDatabase,
        rules: List<BlockRuleBackupRecord>,
        visibility: TransferVaultVisibility = TransferVaultVisibility.Unrestricted,
    ): Int {
        if (rules.isEmpty()) return 0
        val dao = db.blockRuleDao()
        val existing = dao.getAllRules()
        val existingByKey = existing.associateBy { "${it.ruleType}:${it.normalizedPattern}" }
        val existingById = existing.associateBy { it.ruleId }
        val toUpsert =
            rules.mapNotNull { record ->
                buildMergedBlockRuleEntity(
                    record = record,
                    existingByKey = existingByKey,
                    existingById = existingById,
                    visibility = visibility,
                )
            }
        for (chunk in toUpsert.chunked(DB_BATCH_SIZE)) {
            dao.upsertRulesInTransaction(chunk)
        }
        return toUpsert.size
    }

    @Suppress("ReturnCount")
    suspend fun mergeTrustedSenders(
        db: PrivateSmsDatabase,
        senders: List<TrustedSenderBackupRecord>,
        visibility: TransferVaultVisibility = TransferVaultVisibility.Unrestricted,
    ): Int {
        if (senders.isEmpty() || visibility == TransferVaultVisibility.FailClosed) return 0
        val snapshot = (visibility as? TransferVaultVisibility.Filtered)?.snapshot
        val candidates = filterTrustedSenderCandidates(senders, snapshot)
        if (candidates.isEmpty()) return 0
        val dao = db.trustedSenderDao()
        val existingByNormalized =
            dao
                .getByNormalizedAddresses(candidates.map { it.first.first })
                .associateByTo(mutableMapOf()) { BlockRuleMatcher.normalizeTrustedSenderAddress(it.normalizedAddress) }
        val existingVaultedIds = loadVaultedTrustedSenderIds(dao, snapshot)
        val pendingByNormalized = LinkedHashMap<String, TrustedSenderEntity>()
        for ((keys, record) in candidates) {
            val (normalized, display, trustedId) = keys
            if (trustedId in existingVaultedIds) continue
            val existing = existingByNormalized[normalized]
            if (existing != null && existing.updatedAtEpochMillis > record.updatedAtEpochMillis) continue
            val entity =
                TrustedSenderEntity(
                    trustedId = existing?.trustedId ?: trustedId,
                    displayAddress = display,
                    normalizedAddress = normalized,
                    note = record.note?.trim()?.takeIf { it.isNotEmpty() },
                    createdAtEpochMillis = existing?.createdAtEpochMillis ?: record.createdAtEpochMillis,
                    updatedAtEpochMillis = record.updatedAtEpochMillis,
                )
            existingByNormalized[normalized] = entity
            pendingByNormalized[normalized] = entity
        }
        for (chunk in pendingByNormalized.values.toList().chunked(DB_BATCH_SIZE)) {
            dao.upsertAll(chunk)
        }
        return pendingByNormalized.size
    }
}

@Suppress("ReturnCount")
private fun buildMergedSenderRuleEntity(
    rule: ScopedSenderRuleBackupRecord,
    existingByComposite: Map<String, ScopedMoveRuleEntity>,
    existingById: Map<String, ScopedMoveRuleEntity>,
    snapshot: com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot?,
): ScopedMoveRuleEntity? {
    if (isSenderRuleHiddenBySnapshot(rule.normalizedSender, rule.displaySender, snapshot)) return null
    val match = existingByComposite[rule.scopedCompositeKey] ?: existingById[rule.ruleId]
    if (match != null && isSenderRuleHiddenBySnapshot(match.normalizedSender, match.displaySender, snapshot)) {
        return null
    }
    if (match != null && match.updatedAtEpochMs > rule.updatedAtEpochMs) return null
    val category =
        SmsCategory.entries.firstOrNull {
            it.name.equals(rule.targetCategory.trim(), ignoreCase = true)
        } ?: SmsCategory.PERSONAL
    val scope =
        RuleScope.entries.firstOrNull {
            it.name.equals(rule.scope.trim(), ignoreCase = true)
        } ?: RuleScope.ALL_NON_OTP
    return ScopedMoveRuleEntity(
        ruleId = match?.ruleId ?: rule.ruleId,
        normalizedSender = rule.normalizedSender,
        displaySender = rule.displaySender,
        scope = scope.name,
        targetCategory = category.name,
        customFolderName = rule.customFolderName,
        normalizedTemplateHash = rule.normalizedTemplateHash.orEmpty(),
        scopedCompositeKey = rule.scopedCompositeKey,
        intentLabelsCsv = rule.intentLabelsCsv,
        createdAtEpochMs = match?.createdAtEpochMs ?: rule.createdAtEpochMs,
        updatedAtEpochMs = rule.updatedAtEpochMs,
    )
}

private fun isSenderRuleHiddenBySnapshot(
    normalizedSender: String,
    displaySender: String,
    snapshot: com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot?,
): Boolean =
    snapshot != null &&
        SettingsAndRulesTransferVaultPolicy.isSenderRuleVaulted(
            normalizedSender = normalizedSender,
            displaySender = displaySender,
            snapshot = snapshot,
        )

@Suppress("ReturnCount")
private fun buildMergedBlockRuleEntity(
    record: BlockRuleBackupRecord,
    existingByKey: Map<String, BlockRuleEntity>,
    existingById: Map<String, BlockRuleEntity>,
    visibility: TransferVaultVisibility,
): BlockRuleEntity? {
    val ruleId = record.ruleId.trim()
    if (ruleId.isEmpty()) return null
    val validated =
        BlockRuleValidator.validateAndNormalize(
            rawRuleType = record.ruleType,
            rawPattern = record.pattern,
        ) ?: return null
    if (isIncomingBlockRuleRestricted(record, validated.ruleType, validated.displayPattern, validated.normalizedPattern, visibility)) {
        return null
    }
    val snapshot = (visibility as? TransferVaultVisibility.Filtered)?.snapshot
    val match = existingByKey["${validated.ruleType}:${validated.normalizedPattern}"] ?: existingById[ruleId]
    if (match != null && isBlockRuleHiddenBySnapshot(match.pattern, match.normalizedPattern, snapshot)) {
        return null
    }
    if (match != null && match.updatedAtEpochMillis > record.updatedAtEpochMillis) return null
    return BlockRuleEntity(
        ruleId = match?.ruleId ?: ruleId,
        ruleType = validated.ruleType,
        pattern = validated.displayPattern,
        normalizedPattern = validated.normalizedPattern,
        createdAtEpochMillis = match?.createdAtEpochMillis ?: record.createdAtEpochMillis,
        updatedAtEpochMillis = record.updatedAtEpochMillis,
        isEnabled = record.isEnabled,
    )
}

private fun isIncomingBlockRuleRestricted(
    record: BlockRuleBackupRecord,
    validatedRuleType: String,
    validatedDisplayPattern: String,
    validatedNormalizedPattern: String,
    visibility: TransferVaultVisibility,
): Boolean =
    when (visibility) {
        TransferVaultVisibility.Unrestricted -> false
        TransferVaultVisibility.FailClosed ->
            !SettingsAndRulesTransferVaultPolicy.isNonContactBlockRuleType(validatedRuleType)
        is TransferVaultVisibility.Filtered ->
            isBlockRuleHiddenBySnapshot(record.pattern, record.normalizedPattern, visibility.snapshot) ||
                isBlockRuleHiddenBySnapshot(validatedDisplayPattern, validatedNormalizedPattern, visibility.snapshot)
    }

private fun isBlockRuleHiddenBySnapshot(
    pattern: String,
    normalizedPattern: String,
    snapshot: com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot?,
): Boolean =
    snapshot != null &&
        SettingsAndRulesTransferVaultPolicy.isBlockRuleVaulted(
            pattern = pattern,
            normalizedPattern = normalizedPattern,
            snapshot = snapshot,
        )

private fun filterTrustedSenderCandidates(
    senders: List<TrustedSenderBackupRecord>,
    snapshot: com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot?,
): List<Pair<Triple<String, String, String>, TrustedSenderBackupRecord>> =
    senders.mapNotNull { record ->
        val normalized = BlockRuleMatcher.normalizeTrustedSenderAddress(record.normalizedAddress)
        val display = record.displayAddress.trim()
        val trustedId = record.trustedId.trim()
        if (normalized.isEmpty() || display.isEmpty() || trustedId.isEmpty()) return@mapNotNull null
        val isHidden =
            snapshot != null &&
                SettingsAndRulesTransferVaultPolicy.isTrustedSenderVaulted(
                    normalizedAddress = normalized,
                    displayAddress = display,
                    snapshot = snapshot,
                )
        if (isHidden) null else Triple(normalized, display, trustedId) to record
    }

private suspend fun loadVaultedTrustedSenderIds(
    dao: com.mysmsapp.privatesms.core.database.TrustedSenderDao,
    snapshot: com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot?,
): Set<String> {
    if (snapshot == null) return emptySet()
    return dao
        .getAll()
        .filter { entity ->
            SettingsAndRulesTransferVaultPolicy.isTrustedSenderVaulted(
                normalizedAddress = entity.normalizedAddress,
                displayAddress = entity.displayAddress,
                snapshot = snapshot,
            )
        }.mapTo(HashSet()) { it.trustedId }
}
