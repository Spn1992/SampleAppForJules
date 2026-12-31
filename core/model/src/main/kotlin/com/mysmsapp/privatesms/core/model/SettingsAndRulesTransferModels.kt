package com.mysmsapp.privatesms.core.model

import java.io.InputStream
import java.io.OutputStream

enum class SettingsAndRulesTransferError {
    FILE_TOO_LARGE,
    EMPTY_FILE,
    INVALID_JSON,
    UNSUPPORTED_SCHEMA_VERSION,
    TOO_MANY_ITEMS,
    IO_ERROR,
}

data class SettingsAndRulesTransferCounts(
    val settingsCount: Int = 0,
    val customFoldersCount: Int = 0,
    val senderRulesCount: Int = 0,
    val keywordRulesCount: Int = 0,
    val blockRulesCount: Int = 0,
    val trustedSendersCount: Int = 0,
) {
    val totalRulesCount: Int
        get() = senderRulesCount + keywordRulesCount + blockRulesCount + trustedSendersCount

    val totalItemsCount: Int
        get() = settingsCount + customFoldersCount + totalRulesCount
}

sealed interface SettingsAndRulesExportResult {
    data class Success(
        val counts: SettingsAndRulesTransferCounts,
    ) : SettingsAndRulesExportResult

    data class Failure(
        val reason: SettingsAndRulesTransferError,
    ) : SettingsAndRulesExportResult
}

data class SettingsAndRulesImportPreview(
    val schemaVersion: Int,
    val exportedAtEpochMillis: Long?,
    val counts: SettingsAndRulesTransferCounts,
    val skippedEntriesCount: Int = 0,
)

data class SettingsAndRulesPreparedImport(
    val preview: SettingsAndRulesImportPreview,
    val internalPayload: Any,
)

sealed interface SettingsAndRulesParseResult {
    data class Success(
        val prepared: SettingsAndRulesPreparedImport,
    ) : SettingsAndRulesParseResult

    data class Failure(
        val reason: SettingsAndRulesTransferError,
    ) : SettingsAndRulesParseResult
}

sealed interface SettingsAndRulesApplyResult {
    data class Success(
        val appliedCounts: SettingsAndRulesTransferCounts,
    ) : SettingsAndRulesApplyResult

    data class Failure(
        val reason: SettingsAndRulesTransferError,
    ) : SettingsAndRulesApplyResult
}

/**
 * Cross-module contract for standalone offline JSON export and import of non-sensitive app
 * preferences, custom folders, and sorting/blocking rules without introducing direct
 * `:feature:settings` -> `:feature:backup` dependencies.
 */
interface SettingsAndRulesTransferGateway {
    suspend fun exportToStream(outputStream: OutputStream): SettingsAndRulesExportResult

    suspend fun parseImportPreview(inputStream: InputStream): SettingsAndRulesParseResult

    suspend fun applyPreparedImport(prepared: SettingsAndRulesPreparedImport): SettingsAndRulesApplyResult

    companion object {
        const val DEFAULT_EXPORT_FILE_NAME: String = "mysmsapp-settings-rules.json"
    }
}
