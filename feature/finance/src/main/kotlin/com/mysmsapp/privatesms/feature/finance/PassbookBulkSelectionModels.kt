package com.mysmsapp.privatesms.feature.finance

/**
 * UI test tags for Activity multi-select mode, contextual bulk action bar, and bulk pickers.
 */
object PassbookBulkSelectionTestTags {
    const val SELECT_TOGGLE_BUTTON = "passbook_activity_select_toggle_btn"
    const val SELECTION_BAR = "passbook_activity_bulk_selection_bar"
    const val SELECTED_COUNT = "passbook_activity_bulk_selected_count"
    const val SELECT_ALL_BUTTON = "passbook_activity_bulk_select_all_btn"
    const val CLEAR_SELECTION_BUTTON = "passbook_activity_bulk_clear_btn"
    const val RECATEGORIZE_BUTTON = "passbook_activity_bulk_recategorize_btn"
    const val ADD_TAG_BUTTON = "passbook_activity_bulk_add_tag_btn"
    const val TOGGLE_EXCLUDE_BUTTON = "passbook_activity_bulk_toggle_exclude_btn"
    const val MARK_CLEARED_BUTTON = "passbook_activity_bulk_mark_cleared_btn"
    const val MARK_UNCLEARED_BUTTON = "passbook_activity_bulk_mark_uncleared_btn"
    const val MERGE_BUTTON = "passbook_activity_bulk_merge_btn"
    const val DUPLICATE_BANNER = "passbook_duplicate_review_banner"
    const val DUPLICATE_BANNER_REVIEW_BUTTON = "passbook_duplicate_banner_review_btn"
    const val DUPLICATE_BANNER_DISMISS_BUTTON = "passbook_duplicate_banner_dismiss_btn"
    const val DUPLICATE_REVIEW_SHEET = "passbook_duplicate_review_sheet"
    const val DETAIL_MERGE_BUTTON = "detail_merge_cash_button"
    const val DETAIL_MERGE_SHEET = "passbook_detail_merge_sheet"
    const val CATEGORY_SHEET = "passbook_bulk_category_sheet"
    const val CATEGORY_AUTO_OPTION = "passbook_bulk_category_option_auto"
    const val TAG_SHEET = "passbook_bulk_tag_sheet"
    const val TAG_INPUT = "passbook_bulk_tag_input"
    const val TAG_APPLY_BUTTON = "passbook_bulk_tag_apply_btn"
    const val SNACKBAR_HOST = "passbook_bulk_snackbar_host"

    fun categoryOptionTag(key: PassbookCategoryKey): String = "passbook_bulk_category_option_${key.rawKey}"

    fun quickTagChipTag(tag: String): String = "passbook_bulk_quick_tag_$tag"

    fun rowSelectionIndicatorTag(sourceSmsId: String): String = "txn_row_selected_indicator_$sourceSmsId"

    fun duplicateReviewMergeButtonTag(pairKey: String): String = "passbook_duplicate_review_merge_$pairKey"

    fun duplicateReviewDismissButtonTag(pairKey: String): String = "passbook_duplicate_review_dismiss_$pairKey"

    fun detailMergeCandidateTag(transactionId: String): String = "passbook_detail_merge_candidate_$transactionId"
}

/**
 * Privacy-safe summary of a completed Activity bulk edit used to render confirmation snackbar copy
 * without ever disclosing monetary amounts or account identifiers.
 */
sealed interface PassbookBulkActionKind {
    val affectedCount: Int

    data class Recategorized(
        override val affectedCount: Int,
        val categoryLabel: String?,
    ) : PassbookBulkActionKind

    data class Tagged(
        override val affectedCount: Int,
        val tagSummary: String,
    ) : PassbookBulkActionKind

    data class ExcludedFromSpend(
        override val affectedCount: Int,
    ) : PassbookBulkActionKind

    data class IncludedInSpend(
        override val affectedCount: Int,
    ) : PassbookBulkActionKind

    data class Merged(
        override val affectedCount: Int = 2,
    ) : PassbookBulkActionKind

    data class MarkedCleared(
        override val affectedCount: Int,
        val skippedReconciledCount: Int = 0,
    ) : PassbookBulkActionKind

    data class MarkedUncleared(
        override val affectedCount: Int,
        val skippedReconciledCount: Int = 0,
    ) : PassbookBulkActionKind
}

/**
 * Exact prior-state snapshot enabling one-tap Undo rollback of a Passbook Activity batch action.
 */
sealed interface PassbookBulkUndoAction {
    data class CategoryOverrides(
        val priorCategoryKeyOverrides: Map<String, PassbookCategoryKey?>,
        val priorManualCashCategories: Map<String, PassbookExpenseCategory?> = emptyMap(),
        val priorAnnotations: Map<String, TransactionAnnotation?> = emptyMap(),
    ) : PassbookBulkUndoAction

    data class Annotations(
        val priorAnnotations: Map<String, TransactionAnnotation?>,
    ) : PassbookBulkUndoAction

    data class Merged(
        val keptTransactionId: String,
        val droppedTransactionId: String,
        val restoredManualCashExpense: ManualCashExpense?,
        val priorKeptAnnotation: TransactionAnnotation?,
        val priorDroppedAnnotation: TransactionAnnotation?,
        val priorKeptCategoryKeyOverride: PassbookCategoryKey?,
        val priorDroppedCategoryKeyOverride: PassbookCategoryKey?,
    ) : PassbookBulkUndoAction

    data class ReconciliationStatus(
        val priorAnnotations: Map<String, TransactionAnnotation?>,
    ) : PassbookBulkUndoAction
}

/**
 * Pending confirmation snackbar payload emitted after an Activity batch mutation completes.
 */
data class PassbookBulkActionFeedback(
    val id: Long,
    val kind: PassbookBulkActionKind,
    val undoAction: PassbookBulkUndoAction,
)
