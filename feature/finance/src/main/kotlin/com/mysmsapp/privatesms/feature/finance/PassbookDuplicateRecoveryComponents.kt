@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import android.content.res.Resources
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.component.contextualActionSemantics
import com.mysmsapp.privatesms.core.designsystem.component.shouldReflowAdaptiveLayout
import com.mysmsapp.privatesms.core.designsystem.component.showAccessibleActionSnackbar
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import kotlinx.coroutines.launch
import java.util.Locale

@Suppress("LongParameterList")
internal class PassbookDuplicateMergeController(
    val showDuplicateReviewSheet: Boolean,
    val openDuplicateReviewSheet: () -> Unit,
    val dismissDuplicateReviewSheet: () -> Unit,
    val bulkMergePreviewPair: PassbookDuplicateCandidatePair?,
    val openMergePreviewPair: (String, String) -> Unit,
    val dismissBulkMergePreview: () -> Unit,
    val detailMergeTargetTransaction: FinancialTransaction?,
    val openDetailMergeTarget: (String) -> Unit,
    val dismissDetailMergeTarget: () -> Unit,
    val effectiveMergedDuplicateEntries: List<PassbookMergedDuplicateEntry>,
    val activeInSheetMergeFeedback: PassbookBulkActionFeedback?,
    val activeInSheetMergeErrorMessage: String?,
    val onMergeDuplicateTransactions: (String, String) -> Unit,
    val onDismissDuplicatePair: (String, String) -> Unit,
    val onUnmergeDuplicateLink: (String) -> Unit,
    val onUndoBulkAction: (PassbookBulkUndoAction) -> Unit,
    val onDismissBulkActionFeedback: (Long) -> Unit,
    val onDismissDuplicateMergeError: () -> Unit,
)

@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod", "NestedBlockDepth")
@Composable
internal fun rememberPassbookDuplicateMergeController(
    isFinanceLocked: Boolean,
    effectiveState: PassbookUiState,
    snackbarHostState: SnackbarHostState,
    localBulkFeedback: PassbookBulkActionFeedback?,
    onSetLocalBulkFeedback: (PassbookBulkActionFeedback?) -> Unit,
    onNextLocalFeedbackId: () -> Long,
    onClearLocalSelection: () -> Unit,
    onMergeDuplicateTransactions: ((String, String) -> Unit)?,
    onDismissDuplicatePair: ((String, String) -> Unit)?,
    onUnmergeDuplicateLink: ((String) -> Unit)?,
    onUndoBulkAction: ((PassbookBulkUndoAction) -> Unit)?,
    onDismissBulkActionFeedback: ((Long) -> Unit)?,
    onDismissDuplicateMergeError: ((Long) -> Unit)?,
    effectiveOnSaveManualCashExpense: (ManualCashExpense) -> Unit,
    effectiveOnDeleteManualCashExpense: (String) -> Unit,
): PassbookDuplicateMergeController {
    val context = LocalContext.current
    val resources = LocalResources.current
    val accessibilityManager = LocalAccessibilityManager.current
    val coroutineScope = rememberCoroutineScope()

    var showDuplicateReviewSheet by rememberSaveable { mutableStateOf(false) }
    var bulkMergePreviewFirstId by rememberSaveable { mutableStateOf<String?>(null) }
    var bulkMergePreviewSecondId by rememberSaveable { mutableStateOf<String?>(null) }
    var detailMergeTargetTransactionId by rememberSaveable { mutableStateOf<String?>(null) }
    var localMergeUndoStack by remember { mutableStateOf<List<PassbookBulkActionFeedback>>(emptyList()) }
    var localDuplicateMergeError by remember { mutableStateOf<PassbookDuplicateMergeErrorFeedback?>(null) }

    LaunchedEffect(isFinanceLocked) {
        if (isFinanceLocked) {
            showDuplicateReviewSheet = false
            bulkMergePreviewFirstId = null
            bulkMergePreviewSecondId = null
            detailMergeTargetTransactionId = null
            localMergeUndoStack = emptyList()
            localDuplicateMergeError = null
        }
    }

    val bulkMergePreviewPair =
        remember(
            bulkMergePreviewFirstId,
            bulkMergePreviewSecondId,
            effectiveState.summary.allTransactions,
            isFinanceLocked,
        ) {
            val firstId = bulkMergePreviewFirstId ?: return@remember null
            val secondId = bulkMergePreviewSecondId ?: return@remember null
            resolveBulkMergePreviewPair(
                selectedTransactionIds = setOf(firstId, secondId),
                allTransactions = effectiveState.summary.allTransactions,
                isFinanceLocked = isFinanceLocked,
            )
        }
    val detailMergeTargetTransaction =
        remember(detailMergeTargetTransactionId, effectiveState.summary.allTransactions) {
            val targetId = detailMergeTargetTransactionId ?: return@remember null
            effectiveState.summary.allTransactions.firstOrNull { it.id == targetId }
        }
    val effectiveMergedDuplicateEntries =
        remember(
            effectiveState.mergedDuplicateEntries,
            effectiveState.mergedDuplicateLinks,
            effectiveState.summary.allTransactions,
        ) {
            if (effectiveState.mergedDuplicateEntries.isNotEmpty()) {
                effectiveState.mergedDuplicateEntries
            } else if (effectiveState.mergedDuplicateLinks.isEmpty()) {
                emptyList()
            } else {
                val txnsById = effectiveState.summary.allTransactions.associateBy { it.id }
                effectiveState.mergedDuplicateLinks
                    .sortedByDescending { it.mergedAtEpochMillis }
                    .map { link ->
                        PassbookMergedDuplicateEntry(
                            link = link,
                            keptTransaction = txnsById[link.keptTransactionId],
                            droppedTransaction = txnsById[link.droppedTransactionId],
                        )
                    }
            }
        }

    val effectiveOnMerge: (String, String) -> Unit = { firstId, secondId ->
        if (onMergeDuplicateTransactions != null) {
            onMergeDuplicateTransactions(firstId, secondId)
        } else if (isFinanceLocked) {
            localDuplicateMergeError =
                PassbookDuplicateMergeErrorFeedback(
                    id = onNextLocalFeedbackId(),
                    reason = PassbookDuplicateMergeRejectionReason.FINANCE_LOCKED,
                )
        } else {
            val feedback =
                executeLocalDuplicateMerge(
                    firstId = firstId,
                    secondId = secondId,
                    allTransactions = effectiveState.summary.allTransactions,
                    manualCashExpenses = effectiveState.manualCashExpenses,
                    store = PassbookLocalMetadataStoreRegistry.getOrCreate(context),
                    overrideStore = PassbookCategoryOverrideStoreRegistry.getOrCreate(context),
                    onDeleteManualCashExpense = effectiveOnDeleteManualCashExpense,
                    feedbackId = onNextLocalFeedbackId(),
                )
            if (feedback != null) {
                onClearLocalSelection()
                onSetLocalBulkFeedback(feedback)
                localMergeUndoStack = (localMergeUndoStack + feedback).takeLast(20)
                localDuplicateMergeError = null
            } else {
                localDuplicateMergeError =
                    PassbookDuplicateMergeErrorFeedback(
                        id = onNextLocalFeedbackId(),
                        reason = PassbookDuplicateMergeRejectionReason.INVALID_OR_UNMERGEABLE_PAIR,
                    )
            }
        }
    }

    val effectiveOnDismissPair: (String, String) -> Unit = { firstId, secondId ->
        if (!isFinanceLocked) {
            if (onDismissDuplicatePair != null) {
                onDismissDuplicatePair(firstId, secondId)
            } else {
                val pairKey = PassbookDuplicateMatcher.canonicalDuplicatePairKey(firstId, secondId)
                PassbookLocalMetadataStoreRegistry.getOrCreate(context).dismissDuplicatePair(pairKey)
            }
        }
    }

    val effectiveOnUndo: (PassbookBulkUndoAction) -> Unit = { undoAction ->
        if (onUndoBulkAction != null) {
            onUndoBulkAction(undoAction)
        } else if (!isFinanceLocked) {
            when (undoAction) {
                is PassbookBulkUndoAction.CategoryOverrides ->
                    PassbookCategoryOverrideStoreRegistry
                        .getOrCreate(context)
                        .applyCategoryKeyOverrides(undoAction.priorCategoryKeyOverrides)
                is PassbookBulkUndoAction.Annotations ->
                    PassbookLocalMetadataStoreRegistry
                        .getOrCreate(context)
                        .restoreAnnotations(undoAction.priorAnnotations)
                is PassbookBulkUndoAction.Merged -> {
                    executeLocalDuplicateMergeUndo(
                        undo = undoAction,
                        store = PassbookLocalMetadataStoreRegistry.getOrCreate(context),
                        overrideStore = PassbookCategoryOverrideStoreRegistry.getOrCreate(context),
                        onSaveManualCashExpense = effectiveOnSaveManualCashExpense,
                    )
                    val idx = localMergeUndoStack.indexOfLast { it.undoAction == undoAction }
                    val nextStack =
                        if (idx >= 0) {
                            localMergeUndoStack.toMutableList().apply { removeAt(idx) }
                        } else {
                            localMergeUndoStack
                        }
                    localMergeUndoStack = nextStack
                    if (localBulkFeedback?.undoAction == undoAction) {
                        onSetLocalBulkFeedback(nextStack.lastOrNull())
                    }
                }
                is PassbookBulkUndoAction.ReconciliationStatus ->
                    PassbookLocalMetadataStoreRegistry
                        .getOrCreate(context)
                        .restoreAnnotations(undoAction.priorAnnotations)
            }
        }
    }

    val effectiveOnDismissFeedback: (Long) -> Unit = { feedbackId ->
        if (effectiveState.pendingBulkActionFeedback?.id == feedbackId) {
            onDismissBulkActionFeedback?.invoke(feedbackId)
        }
        if (localBulkFeedback?.id == feedbackId) {
            onSetLocalBulkFeedback(null)
        }
        localMergeUndoStack = localMergeUndoStack.filterNot { it.id == feedbackId }
    }

    val effectiveOnDismissErrorById: (Long) -> Unit = { errorId ->
        if (effectiveState.pendingDuplicateMergeError?.id == errorId) {
            onDismissDuplicateMergeError?.invoke(errorId)
        }
        localDuplicateMergeError = null
    }

    val effectiveBulkFeedback = effectiveState.pendingBulkActionFeedback ?: localBulkFeedback
    val effectiveDuplicateMergeError = effectiveState.pendingDuplicateMergeError ?: localDuplicateMergeError
    val isDuplicateReviewSheetOpen =
        !isFinanceLocked &&
            showDuplicateReviewSheet &&
            (effectiveState.duplicateCandidatePairs.isNotEmpty() || effectiveMergedDuplicateEntries.isNotEmpty())
    val isSinglePairPreviewSheetOpen = !isFinanceLocked && bulkMergePreviewPair != null
    val activeInSheetMergeFeedback =
        if (isDuplicateReviewSheetOpen && effectiveBulkFeedback?.kind is PassbookBulkActionKind.Merged) {
            effectiveBulkFeedback
        } else {
            null
        }
    val activeInSheetMergeErrorMessage =
        if ((isDuplicateReviewSheetOpen || isSinglePairPreviewSheetOpen) && effectiveDuplicateMergeError != null) {
            formatDuplicateMergeErrorMessage(resources, effectiveDuplicateMergeError.reason)
        } else {
            null
        }

    val effectiveOnUnmerge: (String) -> Unit = { droppedId ->
        if (!isFinanceLocked) {
            if (onUnmergeDuplicateLink != null) {
                onUnmergeDuplicateLink(droppedId)
            } else {
                PassbookLocalMetadataStoreRegistry.getOrCreate(context).removeMergedDuplicateLink(droppedId)
                val nextStack =
                    localMergeUndoStack.filterNot {
                        (it.undoAction as? PassbookBulkUndoAction.Merged)?.droppedTransactionId == droppedId
                    }
                localMergeUndoStack = nextStack
                if ((localBulkFeedback?.undoAction as? PassbookBulkUndoAction.Merged)
                        ?.droppedTransactionId == droppedId
                ) {
                    onSetLocalBulkFeedback(nextStack.lastOrNull())
                }
            }
            if (!isDuplicateReviewSheetOpen) {
                coroutineScope.launch {
                    showAccessibleActionSnackbar(
                        snackbarHostState = snackbarHostState,
                        accessibilityManager = accessibilityManager,
                        message = resources.getString(R.string.passbook_duplicate_unmerged_snackbar),
                        actionLabel = null,
                    )
                }
            }
        }
    }

    LaunchedEffect(effectiveBulkFeedback?.id, isDuplicateReviewSheetOpen) {
        val feedback = effectiveBulkFeedback ?: return@LaunchedEffect
        if (isDuplicateReviewSheetOpen && feedback.kind is PassbookBulkActionKind.Merged) {
            return@LaunchedEffect
        }
        val message = formatBulkActionSnackbarMessage(resources, feedback.kind)
        val undoLabel =
            if (feedback.kind.affectedCount > 0) {
                resources.getString(R.string.passbook_bulk_undo_action)
            } else {
                null
            }
        val result =
            showAccessibleActionSnackbar(
                snackbarHostState = snackbarHostState,
                accessibilityManager = accessibilityManager,
                message = message,
                actionLabel = undoLabel,
            )
        if (result == SnackbarResult.ActionPerformed) {
            effectiveOnUndo(feedback.undoAction)
        }
        if (effectiveState.pendingBulkActionFeedback?.id == feedback.id) {
            onDismissBulkActionFeedback?.invoke(feedback.id)
        } else if (localBulkFeedback?.id == feedback.id) {
            onSetLocalBulkFeedback(null)
        }
    }

    LaunchedEffect(
        effectiveDuplicateMergeError?.id,
        isDuplicateReviewSheetOpen,
        isSinglePairPreviewSheetOpen,
    ) {
        val error = effectiveDuplicateMergeError ?: return@LaunchedEffect
        if (isDuplicateReviewSheetOpen || isSinglePairPreviewSheetOpen) {
            return@LaunchedEffect
        }
        showAccessibleActionSnackbar(
            snackbarHostState = snackbarHostState,
            accessibilityManager = accessibilityManager,
            message = formatDuplicateMergeErrorMessage(resources, error.reason),
            actionLabel = null,
        )
        effectiveOnDismissErrorById(error.id)
    }

    return PassbookDuplicateMergeController(
        showDuplicateReviewSheet = showDuplicateReviewSheet,
        openDuplicateReviewSheet = { showDuplicateReviewSheet = true },
        dismissDuplicateReviewSheet = { showDuplicateReviewSheet = false },
        bulkMergePreviewPair = bulkMergePreviewPair,
        openMergePreviewPair = { firstId, secondId ->
            bulkMergePreviewFirstId = firstId
            bulkMergePreviewSecondId = secondId
        },
        dismissBulkMergePreview = {
            bulkMergePreviewFirstId = null
            bulkMergePreviewSecondId = null
        },
        detailMergeTargetTransaction = detailMergeTargetTransaction,
        openDetailMergeTarget = { txnId -> detailMergeTargetTransactionId = txnId },
        dismissDetailMergeTarget = { detailMergeTargetTransactionId = null },
        effectiveMergedDuplicateEntries = effectiveMergedDuplicateEntries,
        activeInSheetMergeFeedback = activeInSheetMergeFeedback,
        activeInSheetMergeErrorMessage = activeInSheetMergeErrorMessage,
        onMergeDuplicateTransactions = effectiveOnMerge,
        onDismissDuplicatePair = effectiveOnDismissPair,
        onUnmergeDuplicateLink = effectiveOnUnmerge,
        onUndoBulkAction = effectiveOnUndo,
        onDismissBulkActionFeedback = effectiveOnDismissFeedback,
        onDismissDuplicateMergeError = {
            effectiveDuplicateMergeError?.id?.let(effectiveOnDismissErrorById)
        },
    )
}

internal fun formatDuplicateMergeErrorMessage(
    resources: Resources,
    reason: PassbookDuplicateMergeRejectionReason,
): String =
    when (reason) {
        PassbookDuplicateMergeRejectionReason.FINANCE_LOCKED ->
            resources.getString(R.string.passbook_duplicate_error_finance_locked)
        PassbookDuplicateMergeRejectionReason.INVALID_OR_UNMERGEABLE_PAIR ->
            resources.getString(R.string.passbook_duplicate_error_unmergeable)
    }

@Composable
internal fun DuplicateReviewUndoBanner(
    message: String,
    onUndoClick: () -> Unit,
    onDismissClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val reflow = shouldReflowAdaptiveLayout(maxWidth = maxWidth, fontScale = fontScale)
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.inverseSurface,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_UNDO_BANNER),
        ) {
            if (reflow) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DuplicateReviewUndoBannerCopy(message = message, modifier = Modifier.fillMaxWidth())
                    AdaptiveActionRow(modifier = Modifier.fillMaxWidth()) {
                        DuplicateReviewUndoBannerActions(
                            onUndoClick = onUndoClick,
                            onDismissClick = onDismissClick,
                        )
                    }
                }
            } else {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DuplicateReviewUndoBannerCopy(message = message, modifier = Modifier.weight(1f))
                    DuplicateReviewUndoBannerActions(
                        onUndoClick = onUndoClick,
                        onDismissClick = onDismissClick,
                    )
                }
            }
        }
    }
}

@Composable
private fun DuplicateReviewUndoBannerCopy(
    message: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.Undo,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.inverseOnSurface,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.inverseOnSurface,
        )
    }
}

@Composable
private fun DuplicateReviewUndoBannerActions(
    onUndoClick: () -> Unit,
    onDismissClick: () -> Unit,
) {
    TextButton(
        onClick = onUndoClick,
        modifier =
            Modifier
                .heightIn(min = 48.dp)
                .testTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_UNDO_BUTTON),
    ) {
        Text(
            text = stringResource(R.string.passbook_bulk_undo_action),
            color = MaterialTheme.colorScheme.inversePrimary,
        )
    }
    IconButton(
        onClick = onDismissClick,
        modifier =
            Modifier
                .size(48.dp)
                .testTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_UNDO_DISMISS_BUTTON),
    ) {
        Icon(
            imageVector = Icons.Outlined.Close,
            contentDescription = stringResource(R.string.passbook_duplicate_undo_dismiss_cd),
            tint = MaterialTheme.colorScheme.inverseOnSurface,
        )
    }
}

@Composable
internal fun DuplicateReviewErrorBanner(
    message: String,
    onDismissClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f)),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_ERROR_BANNER),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier =
                    Modifier
                        .weight(1f)
                        .semantics { liveRegion = LiveRegionMode.Polite },
            )
            IconButton(
                onClick = onDismissClick,
                modifier =
                    Modifier
                        .size(48.dp)
                        .testTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_ERROR_DISMISS_BUTTON),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.passbook_duplicate_error_dismiss_cd),
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
    }
}

@Composable
internal fun PassbookMergedDuplicatesChipBanner(
    mergedCount: Int,
    onOpenMergedDuplicates: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        AdaptiveHeaderRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 8.dp),
            horizontalSpacing = 8.dp,
            verticalSpacing = 4.dp,
            titleContent = { titleModifier ->
                Row(
                    modifier = titleModifier,
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.History,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text =
                            pluralStringResource(
                                R.plurals.passbook_duplicate_merged_entry_button,
                                mergedCount,
                                mergedCount,
                            ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            trailingContent = {
                TextButton(
                    onClick = onOpenMergedDuplicates,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookBulkSelectionTestTags.MERGED_DUPLICATES_ENTRY_BUTTON),
                ) {
                    Text(text = stringResource(R.string.passbook_duplicate_merged_entry_review_cta))
                }
            },
        )
    }
}

@Immutable
internal data class MergedDuplicateRowLayout(
    val reflow: Boolean,
    val merchantMaxLines: Int,
    val textOverflow: TextOverflow,
)

internal fun computeMergedDuplicateRowLayout(
    availableWidth: Dp,
    fontScale: Float,
): MergedDuplicateRowLayout =
    MergedDuplicateRowLayout(
        reflow = shouldReflowAdaptiveLayout(maxWidth = availableWidth, fontScale = fontScale),
        merchantMaxLines =
            adaptiveMaxLines(
                fontScale = fontScale,
                availableWidth = availableWidth,
                standardMaxLines = 1,
            ),
        textOverflow =
            adaptiveTextOverflow(
                fontScale = fontScale,
                availableWidth = availableWidth,
            ),
    )

internal fun LazyListScope.mergedDuplicatesRecoveryItems(
    entries: List<PassbookMergedDuplicateEntry>,
    hideBalances: Boolean,
    rowLayout: MergedDuplicateRowLayout,
    locale: Locale,
    onUnmergeDuplicateLink: (String) -> Unit,
) {
    if (entries.isEmpty()) return
    item(
        key = "merged_duplicates_section_header",
        contentType = "merged_duplicates_section_header",
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(PassbookBulkSelectionTestTags.MERGED_DUPLICATES_SECTION),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.passbook_duplicate_merged_section_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.passbook_duplicate_merged_section_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    items(
        items = entries,
        key = { entry -> "merged_duplicate_entry_${entry.link.droppedTransactionId}" },
        contentType = { "merged_duplicate_entry_card" },
    ) { entry ->
        MergedDuplicateEntryCard(
            entry = entry,
            hideBalances = hideBalances,
            showKeptLabel = true,
            rowLayout = rowLayout,
            locale = locale,
            unmergeButtonTag =
                PassbookBulkSelectionTestTags.reviewUnmergeButtonTag(entry.link.droppedTransactionId),
            onUnmergeClick = { onUnmergeDuplicateLink(entry.link.droppedTransactionId) },
        )
    }
}

@Composable
internal fun MergedDuplicatesRecoverySection(
    entries: List<PassbookMergedDuplicateEntry>,
    hideBalances: Boolean,
    onUnmergeDuplicateLink: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (entries.isEmpty()) return
    val fontScale = LocalDensity.current.fontScale
    val locale = LocalLocale.current.platformLocale
    BoxWithConstraints(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookBulkSelectionTestTags.MERGED_DUPLICATES_SECTION),
    ) {
        val rowLayout =
            computeMergedDuplicateRowLayout(
                availableWidth = (maxWidth - 24.dp).coerceAtLeast(0.dp),
                fontScale = fontScale,
            )
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.passbook_duplicate_merged_section_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.passbook_duplicate_merged_section_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            entries.forEach { entry ->
                MergedDuplicateEntryCard(
                    entry = entry,
                    hideBalances = hideBalances,
                    showKeptLabel = true,
                    rowLayout = rowLayout,
                    locale = locale,
                    unmergeButtonTag =
                        PassbookBulkSelectionTestTags.reviewUnmergeButtonTag(entry.link.droppedTransactionId),
                    onUnmergeClick = { onUnmergeDuplicateLink(entry.link.droppedTransactionId) },
                )
            }
        }
    }
}

@Composable
internal fun TransactionDetailMergedDuplicatesCard(
    entries: List<PassbookMergedDuplicateEntry>,
    hideBalances: Boolean,
    onUnmergeDuplicateLink: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (entries.isEmpty()) return
    val fontScale = LocalDensity.current.fontScale
    val locale = LocalLocale.current.platformLocale
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookBulkSelectionTestTags.DETAIL_MERGED_DUPLICATES_CARD),
    ) {
        BoxWithConstraints(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
        ) {
            val rowLayout =
                computeMergedDuplicateRowLayout(
                    availableWidth = maxWidth,
                    fontScale = fontScale,
                )
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SectionHeader(
                    title = stringResource(R.string.passbook_duplicate_merged_section_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.passbook_duplicate_golden_safety_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                entries.forEachIndexed { index, entry ->
                    MergedDuplicateEntryRow(
                        entry = entry,
                        hideBalances = hideBalances,
                        showKeptLabel = false,
                        rowLayout = rowLayout,
                        locale = locale,
                        unmergeButtonTag =
                            PassbookBulkSelectionTestTags.detailUnmergeButtonTag(entry.link.droppedTransactionId),
                        onUnmergeClick = { onUnmergeDuplicateLink(entry.link.droppedTransactionId) },
                    )
                    if (index < entries.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    }
                }
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun MergedDuplicateEntryCard(
    entry: PassbookMergedDuplicateEntry,
    hideBalances: Boolean,
    showKeptLabel: Boolean,
    rowLayout: MergedDuplicateRowLayout,
    locale: Locale,
    unmergeButtonTag: String,
    onUnmergeClick: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        MergedDuplicateEntryRow(
            entry = entry,
            hideBalances = hideBalances,
            showKeptLabel = showKeptLabel,
            rowLayout = rowLayout,
            locale = locale,
            unmergeButtonTag = unmergeButtonTag,
            onUnmergeClick = onUnmergeClick,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun MergedDuplicateEntryRow(
    entry: PassbookMergedDuplicateEntry,
    hideBalances: Boolean,
    showKeptLabel: Boolean,
    rowLayout: MergedDuplicateRowLayout,
    locale: Locale,
    unmergeButtonTag: String,
    onUnmergeClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val droppedTxn = entry.droppedTransaction
    val keptTxn = entry.keptTransaction
    val merchant =
        droppedTxn?.merchantDisplayName?.ifBlank { droppedTxn.merchantRaw }
            ?: stringResource(R.string.passbook_duplicate_merged_hidden_fallback)
    val dateEpochMillis = droppedTxn?.occurredAtEpochMillis ?: entry.link.mergedAtEpochMillis
    val formattedDate =
        remember(dateEpochMillis, locale) {
            PassbookDateFormatters.formatDayMonth(dateEpochMillis, locale = locale)
        }
    val sourceLabel = droppedTxn?.let { resolveRecoverySourceLabel(it) }.orEmpty()
    val keptMerchant = keptTxn?.merchantDisplayName?.ifBlank { keptTxn.merchantRaw }.orEmpty()
    val unmergeCtaLabel = stringResource(R.string.passbook_duplicate_unmerge_cta)
    val actionContext =
        remember(merchant, formattedDate, sourceLabel) {
            listOf(merchant, formattedDate, sourceLabel)
                .filter { it.isNotBlank() }
                .joinToString(", ")
        }

    if (rowLayout.reflow) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MergedDuplicateEntryDetails(
                merchant = merchant,
                droppedTxn = droppedTxn,
                formattedDate = formattedDate,
                sourceLabel = sourceLabel,
                keptMerchant = keptMerchant.takeIf { showKeptLabel && it.isNotBlank() },
                hideBalances = hideBalances,
                merchantMaxLines = rowLayout.merchantMaxLines,
                textOverflow = rowLayout.textOverflow,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(
                onClick = onUnmergeClick,
                shape = CircleShape,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .contextualActionSemantics(
                            visibleLabel = unmergeCtaLabel,
                            context = actionContext,
                        ).testTag(unmergeButtonTag),
            ) {
                Text(unmergeCtaLabel)
            }
        }
    } else {
        Row(
            modifier = modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MergedDuplicateEntryDetails(
                merchant = merchant,
                droppedTxn = droppedTxn,
                formattedDate = formattedDate,
                sourceLabel = sourceLabel,
                keptMerchant = keptMerchant.takeIf { showKeptLabel && it.isNotBlank() },
                hideBalances = hideBalances,
                merchantMaxLines = rowLayout.merchantMaxLines,
                textOverflow = rowLayout.textOverflow,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = onUnmergeClick,
                shape = CircleShape,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .contextualActionSemantics(
                            visibleLabel = unmergeCtaLabel,
                            context = actionContext,
                        ).testTag(unmergeButtonTag),
            ) {
                Text(unmergeCtaLabel)
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun MergedDuplicateEntryDetails(
    merchant: String,
    droppedTxn: FinancialTransaction?,
    formattedDate: String,
    sourceLabel: String,
    keptMerchant: String?,
    hideBalances: Boolean,
    merchantMaxLines: Int,
    textOverflow: androidx.compose.ui.text.style.TextOverflow,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = merchant,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = merchantMaxLines,
            overflow = textOverflow,
        )
        if (droppedTxn != null) {
            val amountDisplay =
                passbookMaskedAmountDisplay(
                    paise = droppedTxn.amountPaise,
                    hideBalances = hideBalances,
                    currencyCode = droppedTxn.currencyCode,
                )
            PassbookMaskedText(
                visualText = "${amountDisplay.visualText} · $formattedDate",
                spokenText = "${amountDisplay.spokenText}, $formattedDate",
                isMasked = hideBalances,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                text = formattedDate,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (sourceLabel.isNotBlank()) {
            Text(
                text = sourceLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        if (keptMerchant != null) {
            Text(
                text = stringResource(R.string.passbook_duplicate_merged_into_label, keptMerchant),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = merchantMaxLines,
                overflow = textOverflow,
            )
        }
    }
}

@Composable
private fun resolveRecoverySourceLabel(transaction: FinancialTransaction): String =
    when {
        isManualCashTransaction(transaction) -> stringResource(R.string.passbook_duplicate_source_manual)
        isImportedCsvTransaction(transaction) -> stringResource(R.string.passbook_duplicate_source_imported)
        else -> stringResource(R.string.passbook_duplicate_source_sms)
    }
