package com.mysmsapp.privatesms.feature.blocking

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns

internal fun resolveDocumentDisplayName(
    contentResolver: ContentResolver,
    uri: Uri,
): String? =
    runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx) else null
            } else {
                null
            }
        }
    }.getOrNull() ?: uri.lastPathSegment

enum class BlocklistImportFormat {
    JSON,
    TXT,
    CSV,
    SYSTEM_BLOCKLIST,
}

enum class BlocklistImportMode {
    MERGE,
    REPLACE,
}

data class ImportedBlockRuleCandidate(
    val kind: BlockingRuleKind,
    val displayPattern: String,
    val normalizedPattern: String,
    val createdAtEpochMillis: Long? = null,
    val isEnabled: Boolean = true,
) {
    val dedupKey: Pair<String, String>
        get() = kind.storageType to normalizedPattern
}

data class ImportedTrustedSenderCandidate(
    val displayAddress: String,
    val comparisonKey: String,
    val normalizedAddress: String,
)

data class ParsedBlocklistImport(
    val format: BlocklistImportFormat,
    val rules: List<ImportedBlockRuleCandidate>,
    val trustedSenders: List<ImportedTrustedSenderCandidate>,
    val inFileDuplicateCount: Int,
    val skippedInvalidCount: Int,
)

data class BlocklistImportModeCounts(
    val newRulesCount: Int,
    val newTrustedSendersCount: Int,
    val duplicateCount: Int,
    val skippedInvalidCount: Int,
)

data class BlocklistImportPreviewData(
    val parsed: ParsedBlocklistImport,
    val mergeCounts: BlocklistImportModeCounts,
    val replaceCounts: BlocklistImportModeCounts,
) {
    fun countsFor(mode: BlocklistImportMode): BlocklistImportModeCounts =
        when (mode) {
            BlocklistImportMode.MERGE -> mergeCounts
            BlocklistImportMode.REPLACE -> replaceCounts
        }
}

data class BlocklistImportApplyResult(
    val mode: BlocklistImportMode,
    val appliedRulesCount: Int,
    val appliedTrustedSendersCount: Int,
    val duplicateCount: Int,
    val skippedInvalidCount: Int,
    val insertedRuleIds: List<String> = emptyList(),
    val reEnabledRuleIds: List<String> = emptyList(),
) {
    val reEnabledRulesCount: Int
        get() = reEnabledRuleIds.size
}

enum class BlocklistTransferErrorReason {
    EMPTY_FILE,
    FILE_TOO_LARGE,
    TOO_MANY_ROWS,
    UNSUPPORTED_SCHEMA_VERSION,
    MALFORMED_JSON,
    UNREADABLE_STREAM,
    EXPORT_WRITE_FAILED,
    APPLY_FAILED,
}

sealed interface BlocklistParseResult {
    data class Success(
        val parsed: ParsedBlocklistImport,
    ) : BlocklistParseResult

    data class Failure(
        val reason: BlocklistTransferErrorReason,
    ) : BlocklistParseResult
}

sealed interface BlocklistTransferBanner {
    data class ExportSuccess(
        val rulesCount: Int,
        val trustedSendersCount: Int,
    ) : BlocklistTransferBanner

    data class ImportSuccess(
        val mode: BlocklistImportMode,
        val appliedRulesCount: Int,
        val appliedTrustedSendersCount: Int,
        val duplicateCount: Int,
        val skippedInvalidCount: Int,
    ) : BlocklistTransferBanner

    data class Error(
        val reason: BlocklistTransferErrorReason,
    ) : BlocklistTransferBanner
}
