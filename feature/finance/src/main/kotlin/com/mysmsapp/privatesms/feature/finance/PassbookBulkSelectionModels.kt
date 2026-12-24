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
    const val CATEGORY_SHEET = "passbook_bulk_category_sheet"
    const val CATEGORY_AUTO_OPTION = "passbook_bulk_category_option_auto"
    const val TAG_SHEET = "passbook_bulk_tag_sheet"
    const val TAG_INPUT = "passbook_bulk_tag_input"
    const val TAG_APPLY_BUTTON = "passbook_bulk_tag_apply_btn"
    const val SNACKBAR_HOST = "passbook_bulk_snackbar_host"

    fun categoryOptionTag(key: PassbookCategoryKey): String = "passbook_bulk_category_option_${key.rawKey}"

    fun quickTagChipTag(tag: String): String = "passbook_bulk_quick_tag_$tag"

    fun rowSelectionIndicatorTag(sourceSmsId: String): String = "txn_row_selected_indicator_$sourceSmsId"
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
}

/**
 * Pending confirmation snackbar payload emitted after an Activity batch mutation completes.
 */
data class PassbookBulkActionFeedback(
    val id: Long,
    val kind: PassbookBulkActionKind,
    val undoAction: PassbookBulkUndoAction,
)
