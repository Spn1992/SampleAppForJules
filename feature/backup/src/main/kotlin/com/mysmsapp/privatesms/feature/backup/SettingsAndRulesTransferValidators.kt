package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.database.BlockRuleValidator
import com.mysmsapp.privatesms.core.model.SettingsAndRulesTransferError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

internal object SettingsAndRulesTransferValidators {
    private const val UTF8_BOM = '\uFEFF'

    fun parseValidatedRoot(
        parseJson: Json,
        rawText: String,
    ): JsonObject? {
        val trimmed = rawText.removePrefix(UTF8_BOM.toString()).trim()
        if (trimmed.isEmpty()) return null
        return try {
            parseJson.parseToJsonElement(trimmed) as? JsonObject
        } catch (_: Exception) {
            null
        }
    }

    fun classifyRootFailure(rawText: String): StandaloneSettingsParseOutcome.Failure {
        val trimmed = rawText.removePrefix(UTF8_BOM.toString()).trim()
        val reason =
            if (trimmed.isEmpty()) {
                SettingsAndRulesTransferError.EMPTY_FILE
            } else {
                SettingsAndRulesTransferError.INVALID_JSON
            }
        return StandaloneSettingsParseOutcome.Failure(reason)
    }

    fun isValidFolder(record: CustomFolderBackupRecord): Boolean =
        record.folderId.isNotBlank() && record.displayName.isNotBlank() && record.normalizedName.isNotBlank()

    fun isValidSenderRule(record: ScopedSenderRuleBackupRecord): Boolean =
        record.ruleId.isNotBlank() && record.normalizedSender.isNotBlank() && record.scopedCompositeKey.isNotBlank()

    fun isValidKeywordRule(record: KeywordSortingRuleBackupRecord): Boolean = record.ruleId.isNotBlank() && record.keyword.isNotBlank()

    fun validateAndNormalizeBlockRule(record: BlockRuleBackupRecord): BlockRuleBackupRecord? {
        if (record.ruleId.isBlank()) return null
        val validated =
            BlockRuleValidator.validateAndNormalize(
                rawRuleType = record.ruleType,
                rawPattern = record.pattern,
            ) ?: return null
        return record.copy(
            ruleType = validated.ruleType,
            pattern = validated.displayPattern,
            normalizedPattern = validated.normalizedPattern,
        )
    }

    fun isValidBlockRule(record: BlockRuleBackupRecord): Boolean = validateAndNormalizeBlockRule(record) != null

    fun isValidTrustedSender(record: TrustedSenderBackupRecord): Boolean =
        record.trustedId.isNotBlank() && record.displayAddress.isNotBlank() && record.normalizedAddress.isNotBlank()
}
