package com.mysmsapp.privatesms.feature.finance

import androidx.annotation.StringRes
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection

const val IMPORTED_CSV_ID_PREFIX: String = "csv_import:"

fun isImportedCsvTransaction(txn: FinancialTransaction): Boolean = isImportedCsvTransactionId(txn.id)

fun isImportedCsvTransactionId(transactionId: String): Boolean = transactionId.startsWith(IMPORTED_CSV_ID_PREFIX)

enum class CsvImportSourcePreset(
    @StringRes val labelResId: Int,
) {
    PASSBOOK_EXPORT(R.string.passbook_csv_import_preset_passbook),
    BLUECOINS_STANDARD(R.string.passbook_csv_import_preset_bluecoins_standard),
    BLUECOINS_ADVANCED(R.string.passbook_csv_import_preset_bluecoins_advanced),
    OFX_QFX(R.string.passbook_csv_import_preset_ofx_qfx),
    QIF(R.string.passbook_csv_import_preset_qif),
    CUSTOM_CSV(R.string.passbook_csv_import_preset_custom),
    ;

    val autoSkipsColumnMapping: Boolean
        get() = this != CUSTOM_CSV

    val supportsColumnMapping: Boolean
        get() = this != OFX_QFX && this != QIF

    companion object {
        fun fromPersistedNameOrDefault(raw: String?): CsvImportSourcePreset =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: CUSTOM_CSV
    }
}

enum class CsvAmountMode {
    SINGLE_SIGNED,
    SEPARATE_DEBIT_CREDIT,
}

enum class CsvDateOrder(
    @StringRes val labelResId: Int,
) {
    AUTO(R.string.passbook_csv_import_date_order_auto),
    DMY(R.string.passbook_csv_import_date_order_dmy),
    MDY(R.string.passbook_csv_import_date_order_mdy),
}

data class CsvColumnMapping(
    val dateColumnIndex: Int? = null,
    val dateOrder: CsvDateOrder = CsvDateOrder.AUTO,
    val merchantColumnIndex: Int? = null,
    val amountMode: CsvAmountMode = CsvAmountMode.SINGLE_SIGNED,
    val amountColumnIndex: Int? = null,
    val debitColumnIndex: Int? = null,
    val creditColumnIndex: Int? = null,
    val invertSign: Boolean = false,
    val directionColumnIndex: Int? = null,
    val currencyColumnIndex: Int? = null,
    val institutionColumnIndex: Int? = null,
    val accountKindColumnIndex: Int? = null,
    val accountLast4ColumnIndex: Int? = null,
    val paymentRailColumnIndex: Int? = null,
    val stateColumnIndex: Int? = null,
    val categoryColumnIndex: Int? = null,
    val rrnColumnIndex: Int? = null,
    val tagsColumnIndex: Int? = null,
    val noteColumnIndex: Int? = null,
) {
    val isReadyForPreview: Boolean
        get() {
            val hasDate = dateColumnIndex != null
            val hasMerchant = merchantColumnIndex != null
            val hasAmount =
                when (amountMode) {
                    CsvAmountMode.SINGLE_SIGNED -> amountColumnIndex != null
                    CsvAmountMode.SEPARATE_DEBIT_CREDIT -> debitColumnIndex != null || creditColumnIndex != null
                }
            return hasDate && hasMerchant && hasAmount
        }
}

enum class CsvDuplicateMatchReason {
    RRN_MATCH,
    SMS_OVERLAP,
    PREVIOUS_IMPORT_OVERLAP,
    INTRA_FILE_DUPLICATE,
}

data class CsvParsedRowCandidate(
    val lineNumber: Int,
    val occurredAtEpochMillis: Long,
    val merchantRaw: String,
    val merchantNormalized: String,
    val merchantDisplayName: String,
    val amountPaise: Long,
    val direction: TransactionDirection,
    val state: FinancialTransactionState,
    val currencyCode: String,
    val institution: String,
    val accountKind: AccountKind,
    val last4: String,
    val accountId: String,
    val paymentRail: PaymentRail,
    val rrn: String? = null,
    val categoryName: String? = null,
    val tags: List<String> = emptyList(),
    val note: String? = null,
    val duplicateReason: CsvDuplicateMatchReason? = null,
    val includeInImport: Boolean = duplicateReason == null,
) {
    val isProbableDuplicate: Boolean
        get() = duplicateReason != null
}

data class CsvRowValidationError(
    val lineNumber: Int,
    val reason: String,
    val rawRow: String,
)

data class CsvImportDryRunPreview(
    val fileName: String,
    val detectedPreset: CsvImportSourcePreset,
    val headers: List<String>,
    val sampleRows: List<List<String>>,
    val mapping: CsvColumnMapping,
    val totalDataRows: Int,
    val candidates: List<CsvParsedRowCandidate>,
    val errors: List<CsvRowValidationError>,
    val hasAmbiguousDates: Boolean = false,
) {
    val probableDuplicateCount: Int
        get() = candidates.count { it.isProbableDuplicate }

    val selectedToImportCount: Int
        get() = candidates.count { it.includeInImport }

    val skippedDuplicateCount: Int
        get() = candidates.count { it.isProbableDuplicate && !it.includeInImport }
}

data class CsvImportBatchSummary(
    val batchId: String,
    val fileName: String,
    val sourcePreset: CsvImportSourcePreset,
    val totalRows: Int,
    val importedCount: Int,
    val duplicateSkippedCount: Int,
    val errorCount: Int,
    val importedAtEpochMillis: Long,
)

data class ImportedCsvTransactionRecord(
    val transaction: FinancialTransaction,
    val batchId: String,
    val rowNumber: Int,
    val categoryName: String? = null,
    val tags: List<String> = emptyList(),
    val note: String? = null,
)

data class CsvImportCommitResult(
    val batch: CsvImportBatchSummary,
    val importedTransactions: List<ImportedCsvTransactionRecord>,
)

enum class CsvImportWizardStep {
    HOME,
    COLUMN_MAPPING,
    PREVIEW,
    RESULT,
}

sealed interface CsvImportFeedback {
    data object TemplateSaved : CsvImportFeedback

    data object TemplateSaveFailed : CsvImportFeedback

    data class ErrorReportSaved(
        val errorCount: Int,
    ) : CsvImportFeedback

    data object ErrorReportSaveFailed : CsvImportFeedback

    data class BatchUndone(
        val deletedCount: Int,
    ) : CsvImportFeedback

    data object ReadFileFailed : CsvImportFeedback

    data object FileTooLarge : CsvImportFeedback

    data object EmptyFile : CsvImportFeedback

    data object CommitFailed : CsvImportFeedback
}

data class CsvImportUiState(
    val isSheetVisible: Boolean = false,
    val step: CsvImportWizardStep = CsvImportWizardStep.HOME,
    val isBusy: Boolean = false,
    val preview: CsvImportDryRunPreview? = null,
    val lastCommitResult: CsvImportCommitResult? = null,
    val lastCommitErrors: List<CsvRowValidationError> = emptyList(),
    val recentBatches: List<CsvImportBatchSummary> = emptyList(),
    val feedback: CsvImportFeedback? = null,
)
