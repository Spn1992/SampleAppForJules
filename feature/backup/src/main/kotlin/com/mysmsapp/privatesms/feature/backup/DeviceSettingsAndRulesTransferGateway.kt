package com.mysmsapp.privatesms.feature.backup

import androidx.room.withTransaction
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.SettingsAndRulesApplyResult
import com.mysmsapp.privatesms.core.model.SettingsAndRulesExportResult
import com.mysmsapp.privatesms.core.model.SettingsAndRulesParseResult
import com.mysmsapp.privatesms.core.model.SettingsAndRulesPreparedImport
import com.mysmsapp.privatesms.core.model.SettingsAndRulesTransferCounts
import com.mysmsapp.privatesms.core.model.SettingsAndRulesTransferError
import com.mysmsapp.privatesms.core.model.SettingsAndRulesTransferGateway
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
 * Finance Passbook metadata, PIN hashes, passphrases, SQLCipher keys, or OAuth tokens) and Golden
 * Message Safety (never reading, modifying, or deleting SMS/MMS rows).
 */
class DeviceSettingsAndRulesTransferGateway(
    private val databaseProvider: Provider<PrivateSmsDatabase>,
    private val dispatcherProvider: DispatcherProvider,
    private val externalPreferencesContributors: Set<BackupExternalPreferencesContributor>,
    private val logger: PrivacySafeLogger,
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

    private suspend fun collectCurrentBundle(): StandaloneSettingsAndRulesBundle {
        val db = databaseProvider.get()
        val rawSettings = collectAllowlistedSettings(db)
        val (safeSettings, _) = SettingsAndRulesTransferCodec.filterStandaloneSettings(rawSettings)
        return StandaloneSettingsAndRulesBundle(
            settings = safeSettings,
            customFolders = exportCustomFolders(db),
            senderRules = exportSenderRules(db),
            keywordSortingRules = exportKeywordRules(db),
            blockRules = exportBlockRules(db),
            trustedSenders = exportTrustedSenders(db),
        )
    }

    private suspend fun collectAllowlistedSettings(db: PrivateSmsDatabase): Map<String, String> {
        val rawSettings = LinkedHashMap<String, String>()
        val metadataDao = db.appMetadataDao()
        val standaloneKeys =
            BackupSettingsAllowlist.ALLOWED_KEYS.filter {
                SettingsAndRulesTransferCodec.isStandaloneAllowedSettingKey(it)
            }
        for (entity in metadataDao.getByKeys(standaloneKeys)) {
            rawSettings[entity.metadataKey] = entity.metadataValue
        }
        for (entity in metadataDao.getByKeyPrefix(BackupSettingsAllowlist.SIM_SIGNATURE_KEY_PREFIX)) {
            rawSettings[entity.metadataKey] = entity.metadataValue
        }
        for (entity in metadataDao.getByKeyPrefix(BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX)) {
            rawSettings[entity.metadataKey] = entity.metadataValue
        }
        for (contributor in externalPreferencesContributors) {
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
                    rawSettings[key] = value
                }
            }
        }
        return rawSettings
    }

    private suspend fun applyBundleIdempotently(bundle: StandaloneSettingsAndRulesBundle): SettingsAndRulesTransferCounts {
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
            appliedSettings += SettingsAndRulesTransferMerger.mergeAppMetadataSettings(db, metadataSettings)
            appliedFolders = SettingsAndRulesTransferMerger.mergeCustomFolders(db, bundle.customFolders)
            appliedSenderRules = SettingsAndRulesTransferMerger.mergeSenderRules(db, bundle.senderRules)
            appliedKeywordRules = SettingsAndRulesTransferMerger.mergeKeywordSortingRules(db, bundle.keywordSortingRules)
            appliedBlockRules = SettingsAndRulesTransferMerger.mergeBlockRules(db, bundle.blockRules)
            appliedTrustedSenders = SettingsAndRulesTransferMerger.mergeTrustedSenders(db, bundle.trustedSenders)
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

private suspend fun exportSenderRules(db: PrivateSmsDatabase): List<ScopedSenderRuleBackupRecord> =
    db.scopedMoveRuleDao().getAllRules().map { entity ->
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

private suspend fun exportBlockRules(db: PrivateSmsDatabase): List<BlockRuleBackupRecord> =
    db.blockRuleDao().getAllRules().map { entity ->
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

private suspend fun exportTrustedSenders(db: PrivateSmsDatabase): List<TrustedSenderBackupRecord> =
    db.trustedSenderDao().getAll().map { entity ->
        TrustedSenderBackupRecord(
            trustedId = entity.trustedId,
            displayAddress = entity.displayAddress,
            normalizedAddress = entity.normalizedAddress,
            note = entity.note,
            createdAtEpochMillis = entity.createdAtEpochMillis,
            updatedAtEpochMillis = entity.updatedAtEpochMillis,
        )
    }
