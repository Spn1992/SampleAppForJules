package com.mysmsapp.privatesms.feature.backup

import androidx.room.withTransaction
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockedDerivedArtifactPurger
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.SettingsAndRulesApplyResult
import com.mysmsapp.privatesms.core.model.SettingsAndRulesExportResult
import com.mysmsapp.privatesms.core.model.SettingsAndRulesParseResult
import com.mysmsapp.privatesms.core.model.SettingsAndRulesPreparedImport
import com.mysmsapp.privatesms.core.model.SettingsAndRulesTransferCounts
import com.mysmsapp.privatesms.core.model.SettingsAndRulesTransferError
import com.mysmsapp.privatesms.core.model.SettingsAndRulesTransferGateway
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeMetadataKeys
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Provider

/**
 * Offline-first implementation of [SettingsAndRulesTransferGateway] backed by Room DAOs and
 * [BackupExternalPreferencesContributor] stores.
 *
 * Strictly enforces fail-closed settings filtering (never exporting or importing Vault metadata,
 * Finance Passbook metadata, PIN hashes, passphrases, SQLCipher keys, or OAuth tokens),
 * fail-closed Private Vault contact isolation, canonical block rule validation, post-import
 * derived artifact purging, and Golden Message Safety (never reading, modifying, or deleting
 * SMS/MMS rows).
 */
@Suppress("LongParameterList")
class DeviceSettingsAndRulesTransferGateway(
    private val databaseProvider: Provider<PrivateSmsDatabase>,
    private val dispatcherProvider: DispatcherProvider,
    private val externalPreferencesContributors: Set<BackupExternalPreferencesContributor>,
    private val logger: PrivacySafeLogger,
    private val vaultAuthSessionManager: VaultAuthSessionManager? = null,
    private val vaultMembershipResolverProvider: Provider<VaultMembershipResolver>? = null,
    private val scheduleCoordinatorProvider: Provider<DirectBootScheduleCoordinator>? = null,
) : SettingsAndRulesTransferGateway {
    override suspend fun exportToStream(outputStream: OutputStream): SettingsAndRulesExportResult =
        withContext(dispatcherProvider.io) {
            try {
                val bundle = collectCurrentBundle()
                val encoded = SettingsAndRulesTransferCodec.encodeToJson(bundle)
                outputStream.write(encoded.toByteArray(Charsets.UTF_8))
                outputStream.flush()
                SettingsAndRulesExportResult.Success(bundle.toCounts())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                logger.warn(event = "settings_rules_export_failed")
                SettingsAndRulesExportResult.Failure(SettingsAndRulesTransferError.IO_ERROR)
            }
        }

    override suspend fun parseImportPreview(inputStream: InputStream): SettingsAndRulesParseResult =
        withContext(dispatcherProvider.io) {
            try {
                when (val outcome = SettingsAndRulesTransferCodec.parseStream(inputStream)) {
                    is StandaloneSettingsParseOutcome.Success ->
                        SettingsAndRulesParseResult.Success(
                            SettingsAndRulesPreparedImport(
                                preview = outcome.preview,
                                internalPayload = outcome.bundle,
                            ),
                        )
                    is StandaloneSettingsParseOutcome.Failure ->
                        SettingsAndRulesParseResult.Failure(outcome.reason)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                logger.warn(event = "settings_rules_parse_failed")
                SettingsAndRulesParseResult.Failure(SettingsAndRulesTransferError.IO_ERROR)
            }
        }

    override suspend fun applyPreparedImport(prepared: SettingsAndRulesPreparedImport): SettingsAndRulesApplyResult =
        withContext(dispatcherProvider.io) {
            val bundle =
                prepared.internalPayload as? StandaloneSettingsAndRulesBundle
                    ?: return@withContext SettingsAndRulesApplyResult.Failure(SettingsAndRulesTransferError.INVALID_JSON)
            try {
                val applied = applyBundleIdempotently(bundle)
                SettingsAndRulesApplyResult.Success(applied)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                logger.warn(event = "settings_rules_apply_failed")
                SettingsAndRulesApplyResult.Failure(SettingsAndRulesTransferError.IO_ERROR)
            }
        }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun resolveVaultVisibility(): TransferVaultVisibility {
        val isVaultIsolationConfigured = vaultAuthSessionManager != null || vaultMembershipResolverProvider != null
        if (!isVaultIsolationConfigured) return TransferVaultVisibility.Unrestricted
        if (vaultAuthSessionManager?.isUnlocked?.value == true) {
            return TransferVaultVisibility.Unrestricted
        }
        val resolverProvider = vaultMembershipResolverProvider ?: return TransferVaultVisibility.FailClosed
        return try {
            TransferVaultVisibility.Filtered(resolverProvider.get().loadSnapshot())
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            TransferVaultVisibility.FailClosed
        }
    }

    private suspend fun collectCurrentBundle(): StandaloneSettingsAndRulesBundle {
        val visibility = resolveVaultVisibility()
        val db = databaseProvider.get()
        val rawSettings = collectAllowlistedSettings(db = db, visibility = visibility)
        val (safeSettings, _) = SettingsAndRulesTransferCodec.filterStandaloneSettings(rawSettings)
        return StandaloneSettingsAndRulesBundle(
            settings = safeSettings,
            customFolders = exportCustomFolders(db),
            senderRules = exportSenderRules(db = db, visibility = visibility),
            keywordSortingRules = exportKeywordRules(db),
            blockRules = exportBlockRules(db = db, visibility = visibility),
            trustedSenders = exportTrustedSenders(db = db, visibility = visibility),
        )
    }

    private suspend fun collectAllowlistedSettings(
        db: PrivateSmsDatabase,
        visibility: TransferVaultVisibility,
    ): Map<String, String> {
        val rawSettings = LinkedHashMap<String, String>()
        val metadataDao = db.appMetadataDao()
        val standaloneKeys =
            BackupSettingsAllowlist.ALLOWED_KEYS.filter {
                SettingsAndRulesTransferCodec.isStandaloneAllowedSettingKey(it)
            }
        for (entity in metadataDao.getByKeys(standaloneKeys)) {
            putFilteredExportSetting(rawSettings, entity.metadataKey, entity.metadataValue, visibility)
        }
        for (entity in metadataDao.getByKeyPrefix(BackupSettingsAllowlist.SIM_SIGNATURE_KEY_PREFIX)) {
            rawSettings[entity.metadataKey] = entity.metadataValue
        }
        if (visibility != TransferVaultVisibility.FailClosed) {
            for (entity in metadataDao.getByKeyPrefix(BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX)) {
                putFilteredExportSetting(rawSettings, entity.metadataKey, entity.metadataValue, visibility)
            }
        }
        for (contributor in externalPreferencesContributors) {
            collectExternalContributorSettings(rawSettings, contributor, visibility)
        }
        return rawSettings
    }

    private suspend fun collectExternalContributorSettings(
        destination: MutableMap<String, String>,
        contributor: BackupExternalPreferencesContributor,
        visibility: TransferVaultVisibility,
    ) {
        val exported =
            try {
                contributor.exportPreferences()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                logger.warn(event = "settings_rules_external_export_failed")
                emptyMap()
            }
        for ((key, value) in exported) {
            if (key in contributor.managedKeys && SettingsAndRulesTransferCodec.isStandaloneAllowedSettingKey(key)) {
                putFilteredExportSetting(destination, key, value, visibility)
            }
        }
    }

    private suspend fun applyBundleIdempotently(bundle: StandaloneSettingsAndRulesBundle): SettingsAndRulesTransferCounts {
        val visibility = resolveVaultVisibility()
        val db = databaseProvider.get()
        val (safeSettings, _) = SettingsAndRulesTransferCodec.filterStandaloneSettings(bundle.settings)
        val externalKeys = externalPreferencesContributors.flatMapTo(HashSet()) { it.managedKeys }
        val metadataSettings = safeSettings.filterKeys { it !in externalKeys }

        var appliedSettings = 0
        var appliedFolders = 0
        var appliedSenderRules = 0
        var appliedKeywordRules = 0
        var appliedBlockRules = 0
        var appliedTrustedSenders = 0

        db.withTransaction {
            appliedSettings += SettingsAndRulesTransferMerger.mergeAppMetadataSettings(db, metadataSettings, visibility)
            appliedFolders = SettingsAndRulesTransferMerger.mergeCustomFolders(db, bundle.customFolders)
            appliedSenderRules = SettingsAndRulesTransferMerger.mergeSenderRules(db, bundle.senderRules, visibility)
            appliedKeywordRules = SettingsAndRulesTransferMerger.mergeKeywordSortingRules(db, bundle.keywordSortingRules)
            appliedBlockRules = SettingsAndRulesTransferMerger.mergeBlockRules(db, bundle.blockRules, visibility)
            appliedTrustedSenders = SettingsAndRulesTransferMerger.mergeTrustedSenders(db, bundle.trustedSenders, visibility)
        }

        if (appliedBlockRules > 0) {
            purgeDerivedArtifactsForActiveBlockRules(db)
        }

        for (contributor in externalPreferencesContributors) {
            val subset = safeSettings.filterKeys { it in contributor.managedKeys }
            if (subset.isEmpty()) continue
            appliedSettings +=
                try {
                    contributor.restorePreferences(subset)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    logger.warn(event = "settings_rules_external_restore_failed")
                    0
                }
        }

        return SettingsAndRulesTransferCounts(
            settingsCount = appliedSettings,
            customFoldersCount = appliedFolders,
            senderRulesCount = appliedSenderRules,
            keywordRulesCount = appliedKeywordRules,
            blockRulesCount = appliedBlockRules,
            trustedSendersCount = appliedTrustedSenders,
        )
    }

    private suspend fun purgeDerivedArtifactsForActiveBlockRules(db: PrivateSmsDatabase) {
        val coordinatorProvider = scheduleCoordinatorProvider
        BlockedDerivedArtifactPurger.purgeForActiveBlockRules(
            blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao()),
            extractedOfferDao = db.extractedOfferDao(),
            reminderScheduleDao = db.reminderScheduleDao(),
            passbookDao = db.passbookDao(),
            purgeRemindersForSourceMessageIds =
                coordinatorProvider?.let { provider ->
                    { sourceMessageIds, nowEpochMillis ->
                        provider.get().purgeRemindersForSourceMessageIds(
                            sourceMessageIds = sourceMessageIds,
                            nowEpochMillis = nowEpochMillis,
                        )
                    }
                },
            purgeRemindersForNormalizedSenderKeys =
                coordinatorProvider?.let { provider ->
                    { normalizedSenderKeys, nowEpochMillis ->
                        provider.get().purgeRemindersForNormalizedSenderKeys(
                            normalizedSenderKeys = normalizedSenderKeys,
                            nowEpochMillis = nowEpochMillis,
                        )
                    }
                },
        )
    }
}

private fun putFilteredExportSetting(
    destination: MutableMap<String, String>,
    key: String,
    value: String,
    visibility: TransferVaultVisibility,
) {
    val filteredValue = filterMetadataValueForExport(key = key, value = value, visibility = visibility)
    if (filteredValue != null) {
        destination[key] = filteredValue
    }
}

private fun filterMetadataValueForExport(
    key: String,
    value: String,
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
                    SettingsAndRulesTransferVaultPolicy.filterAwayModeExclusionsForExport(
                        rawValue = value,
                        snapshot = visibility.snapshot,
                    )
                else -> value
            }
    }

private suspend fun exportCustomFolders(db: PrivateSmsDatabase): List<CustomFolderBackupRecord> =
    db.customFolderDao().getAllFolders().map { entity ->
        CustomFolderBackupRecord(
            folderId = entity.folderId,
            displayName = entity.displayName,
            normalizedName = entity.normalizedName,
            createdAtEpochMillis = entity.createdAtEpochMillis,
            updatedAtEpochMillis = entity.updatedAtEpochMillis,
            iconKey = entity.iconKey,
            accentColorKey = entity.accentColorKey,
            sortOrder = entity.sortOrder,
        )
    }

private suspend fun exportSenderRules(
    db: PrivateSmsDatabase,
    visibility: TransferVaultVisibility,
): List<ScopedSenderRuleBackupRecord> {
    if (visibility == TransferVaultVisibility.FailClosed) return emptyList()
    val snapshot = (visibility as? TransferVaultVisibility.Filtered)?.snapshot
    return db.scopedMoveRuleDao().getAllRules().mapNotNull { entity ->
        if (snapshot != null &&
            SettingsAndRulesTransferVaultPolicy.isSenderRuleVaulted(
                normalizedSender = entity.normalizedSender,
                displaySender = entity.displaySender,
                snapshot = snapshot,
            )
        ) {
            return@mapNotNull null
        }
        ScopedSenderRuleBackupRecord(
            ruleId = entity.ruleId,
            normalizedSender = entity.normalizedSender,
            displaySender = entity.displaySender,
            targetCategory = entity.targetCategory,
            scope = entity.scope,
            customFolderName = entity.customFolderName,
            normalizedTemplateHash = entity.normalizedTemplateHash.takeIf { it.isNotBlank() },
            scopedCompositeKey = entity.scopedCompositeKey,
            intentLabelsCsv = entity.intentLabelsCsv,
            createdAtEpochMs = entity.createdAtEpochMs,
            updatedAtEpochMs = entity.updatedAtEpochMs,
        )
    }
}

private suspend fun exportKeywordRules(db: PrivateSmsDatabase): List<KeywordSortingRuleBackupRecord> =
    db.keywordSortingRuleDao().getAllSnapshot().map { entity ->
        KeywordSortingRuleBackupRecord(
            ruleId = entity.ruleId,
            keyword = entity.keyword,
            targetCategory = entity.targetCategory,
            customFolderName = entity.customFolderName,
            matchMode = entity.matchMode,
            isEnabled = entity.isEnabled,
            priority = entity.priority,
            createdAtEpochMs = entity.createdAtEpochMs,
            updatedAtEpochMs = entity.updatedAtEpochMs,
        )
    }

private suspend fun exportBlockRules(
    db: PrivateSmsDatabase,
    visibility: TransferVaultVisibility,
): List<BlockRuleBackupRecord> {
    val snapshot = (visibility as? TransferVaultVisibility.Filtered)?.snapshot
    return db.blockRuleDao().getAllRules().mapNotNull { entity ->
        if (visibility == TransferVaultVisibility.FailClosed &&
            !SettingsAndRulesTransferVaultPolicy.isNonContactBlockRuleType(entity.ruleType)
        ) {
            return@mapNotNull null
        }
        if (snapshot != null &&
            SettingsAndRulesTransferVaultPolicy.isBlockRuleVaulted(
                pattern = entity.pattern,
                normalizedPattern = entity.normalizedPattern,
                snapshot = snapshot,
            )
        ) {
            return@mapNotNull null
        }
        BlockRuleBackupRecord(
            ruleId = entity.ruleId,
            ruleType = entity.ruleType,
            pattern = entity.pattern,
            normalizedPattern = entity.normalizedPattern,
            createdAtEpochMillis = entity.createdAtEpochMillis,
            updatedAtEpochMillis = entity.updatedAtEpochMillis,
            isEnabled = entity.isEnabled,
        )
    }
}

private suspend fun exportTrustedSenders(
    db: PrivateSmsDatabase,
    visibility: TransferVaultVisibility,
): List<TrustedSenderBackupRecord> {
    if (visibility == TransferVaultVisibility.FailClosed) return emptyList()
    val snapshot = (visibility as? TransferVaultVisibility.Filtered)?.snapshot
    return db.trustedSenderDao().getAll().mapNotNull { entity ->
        if (snapshot != null &&
            SettingsAndRulesTransferVaultPolicy.isTrustedSenderVaulted(
                normalizedAddress = entity.normalizedAddress,
                displayAddress = entity.displayAddress,
                snapshot = snapshot,
            )
        ) {
            return@mapNotNull null
        }
        TrustedSenderBackupRecord(
            trustedId = entity.trustedId,
            displayAddress = entity.displayAddress,
            normalizedAddress = entity.normalizedAddress,
            note = entity.note,
            createdAtEpochMillis = entity.createdAtEpochMillis,
            updatedAtEpochMillis = entity.updatedAtEpochMillis,
        )
    }
}
