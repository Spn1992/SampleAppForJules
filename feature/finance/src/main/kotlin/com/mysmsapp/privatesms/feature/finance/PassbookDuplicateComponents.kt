@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MergeType
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun PassbookDuplicateReviewBanner(
    candidateCount: Int,
    onReviewClick: () -> Unit,
    onDismissClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .testTag(PassbookBulkSelectionTestTags.DUPLICATE_BANNER),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.MergeType,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(20.dp),
            )
            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text =
                        pluralStringResource(
                            R.plurals.passbook_duplicate_banner_title,
                            candidateCount,
                            candidateCount,
                        ),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Text(
                    text = stringResource(R.string.passbook_duplicate_banner_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                )
            }
            TextButton(
                onClick = onReviewClick,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookBulkSelectionTestTags.DUPLICATE_BANNER_REVIEW_BUTTON),
            ) {
                Text(text = stringResource(R.string.passbook_duplicate_banner_review_cta))
            }
            IconButton(
                onClick = onDismissClick,
                modifier =
                    Modifier
                        .size(48.dp)
                        .testTag(PassbookBulkSelectionTestTags.DUPLICATE_BANNER_DISMISS_BUTTON),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.passbook_duplicate_banner_dismiss_cd),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
    }
}

@Composable
internal fun PassbookDuplicateReviewSheet(
    pairs: List<PassbookDuplicateCandidatePair>,
    annotations: Map<String, TransactionAnnotation>,
    hideBalances: Boolean,
    showDismissPairAction: Boolean = true,
    onMergePair: (keptId: String, droppedId: String) -> Unit,
    onDismissPair: (firstId: String, secondId: String) -> Unit,
    onDismissSheet: () -> Unit,
) {
    MySmsModalBottomSheet(
        onDismissRequest = onDismissSheet,
        allowScrimDismiss = true,
        includeImeInsets = true,
        testTag = PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_SHEET,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        scrollable = false,
    ) {
        SheetFlagSecureEffect()
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.passbook_duplicate_review_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.passbook_duplicate_review_sheet_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (pairs.isEmpty()) {
                Text(
                    text = stringResource(R.string.passbook_duplicate_review_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                pairs.forEach { pair ->
                    DuplicatePairComparisonCard(
                        pair = pair,
                        keptAnnotation = annotations[pair.keptTransaction.id],
                        droppedAnnotation = annotations[pair.droppedTransaction.id],
                        hideBalances = hideBalances,
                        showDismissPairAction = showDismissPairAction,
                        onMergeClick = {
                            onMergePair(pair.keptTransaction.id, pair.droppedTransaction.id)
                        },
                        onNotDuplicateClick = {
                            onDismissPair(pair.keptTransaction.id, pair.droppedTransaction.id)
                        },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(
                    onClick = onDismissSheet,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.passbook_detail_close_cd))
                }
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun DuplicatePairComparisonCard(
    pair: PassbookDuplicateCandidatePair,
    keptAnnotation: TransactionAnnotation?,
    droppedAnnotation: TransactionAnnotation?,
    hideBalances: Boolean,
    showDismissPairAction: Boolean,
    onMergeClick: () -> Unit,
    onNotDuplicateClick: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DuplicateTransactionSideCard(
                    badgeText = stringResource(R.string.passbook_duplicate_keep_badge),
                    isPrimary = true,
                    transaction = pair.keptTransaction,
                    annotation = keptAnnotation,
                    hideBalances = hideBalances,
                    modifier = Modifier.weight(1f),
                )
                DuplicateTransactionSideCard(
                    badgeText =
                        stringResource(
                            if (isManualCashTransaction(pair.droppedTransaction)) {
                                R.string.passbook_duplicate_remove_manual_badge
                            } else {
                                R.string.passbook_duplicate_hide_secondary_badge
                            },
                        ),
                    isPrimary = false,
                    transaction = pair.droppedTransaction,
                    annotation = droppedAnnotation,
                    hideBalances = hideBalances,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = stringResource(R.string.passbook_duplicate_golden_safety_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onMergeClick,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag(PassbookBulkSelectionTestTags.duplicateReviewMergeButtonTag(pair.pairKey)),
                ) {
                    Text(stringResource(R.string.passbook_duplicate_merge_cta))
                }
                if (showDismissPairAction) {
                    OutlinedButton(
                        onClick = onNotDuplicateClick,
                        shape = CircleShape,
                        modifier =
                            Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag(PassbookBulkSelectionTestTags.duplicateReviewDismissButtonTag(pair.pairKey)),
                    ) {
                        Text(stringResource(R.string.passbook_duplicate_not_duplicate_cta))
                    }
                }
            }
        }
    }
}

@Composable
private fun DuplicateTransactionSideCard(
    badgeText: String,
    isPrimary: Boolean,
    transaction: FinancialTransaction,
    annotation: TransactionAnnotation?,
    hideBalances: Boolean,
    modifier: Modifier = Modifier,
) {
    val containerColor =
        if (isPrimary) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f)
        }
    val amountDisplay =
        passbookMaskedAmountDisplay(
            paise = transaction.amountPaise,
            hideBalances = hideBalances,
            currencyCode = transaction.currencyCode,
        ).visualText
    Surface(
        shape = MaterialTheme.shapes.small,
        color = containerColor,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = badgeText,
                style = MaterialTheme.typography.labelSmall,
                color =
                    if (isPrimary) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
            )
            Text(
                text = resolveDuplicateSourceLabel(transaction),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = transaction.merchantDisplayName.ifBlank { transaction.merchantRaw },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = amountDisplay,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = PassbookDateFormatters.formatDayMonth(transaction.occurredAtEpochMillis),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (transaction.last4.isNotBlank() && transaction.last4 != PassbookDuplicateMatcher.UNKNOWN_LAST4) {
                Text(
                    text = "${transaction.institution} ••${transaction.last4}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val hasNote = annotation?.note?.isNotBlank() == true
            val hasTags = annotation?.tags?.isNotEmpty() == true
            if (hasNote || hasTags) {
                Text(
                    text = stringResource(R.string.passbook_duplicate_has_annotations_badge),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
        }
    }
}

@Composable
internal fun PassbookDetailMergeCandidateSheet(
    candidates: List<PassbookDetailMergeCandidate>?,
    hideBalances: Boolean,
    onSelectCandidate: (FinancialTransaction) -> Unit,
    onDismiss: () -> Unit,
) {
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        allowScrimDismiss = true,
        includeImeInsets = true,
        testTag = PassbookBulkSelectionTestTags.DETAIL_MERGE_SHEET,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        scrollable = false,
    ) {
        SheetFlagSecureEffect()
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.passbook_detail_merge_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.passbook_detail_merge_sheet_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            when {
                candidates == null -> Unit
                candidates.isEmpty() -> {
                    Text(
                        text = stringResource(R.string.passbook_detail_merge_no_candidates),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> {
                    candidates.forEachIndexed { index, candidate ->
                        val txn = candidate.transaction
                        val amountDisplay =
                            passbookMaskedAmountDisplay(
                                paise = txn.amountPaise,
                                hideBalances = hideBalances,
                                currencyCode = txn.currencyCode,
                            ).visualText
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = txn.merchantDisplayName.ifBlank { txn.merchantRaw },
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text =
                                            "$amountDisplay · ${PassbookDateFormatters.formatDayMonth(txn.occurredAtEpochMillis)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    val sourceText = resolveDuplicateSourceLabel(txn)
                                    val matchText =
                                        if (candidate.isFuzzyMatch) {
                                            "$sourceText · ${stringResource(R.string.passbook_detail_merge_fuzzy_match_badge)}"
                                        } else {
                                            sourceText
                                        }
                                    Text(
                                        text = matchText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                Button(
                                    onClick = { onSelectCandidate(txn) },
                                    shape = CircleShape,
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag(PassbookBulkSelectionTestTags.detailMergeCandidateTag(txn.id)),
                                ) {
                                    Text(stringResource(R.string.passbook_duplicate_merge_cta))
                                }
                            }
                        }
                        if (index < candidates.lastIndex) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.passbook_cancel))
                }
            }
        }
    }
}

@Composable
private fun resolveDuplicateSourceLabel(transaction: FinancialTransaction): String =
    when {
        isManualCashTransaction(transaction) -> stringResource(R.string.passbook_duplicate_source_manual)
        isImportedCsvTransaction(transaction) -> stringResource(R.string.passbook_duplicate_source_imported)
        else -> stringResource(R.string.passbook_duplicate_source_sms)
    }

@Composable
private fun SheetFlagSecureEffect() {
    val sheetView = LocalView.current
    DisposableEffect(sheetView) {
        val sheetWindow = (sheetView.parent as? DialogWindowProvider)?.window
        val token = sheetWindow?.let(FlagSecureWindowController::acquireFlagSecureToken)
        onDispose {
            if (sheetWindow != null && token != null) {
                FlagSecureWindowController.releaseFlagSecure(sheetWindow, token)
            }
        }
    }
}

internal fun resolveBulkMergePreviewPair(
    selectedTransactionIds: Set<String>,
    allTransactions: List<FinancialTransaction>,
    isFinanceLocked: Boolean,
): PassbookDuplicateCandidatePair? {
    if (isFinanceLocked || selectedTransactionIds.size != 2) return null
    val ids = selectedTransactionIds.toList()
    val first = allTransactions.firstOrNull { it.id == ids[0] } ?: return null
    val second = allTransactions.firstOrNull { it.id == ids[1] } ?: return null
    if (!PassbookDuplicateMatcher.canBulkMergeTransactions(first, second)) return null
    val (kept, dropped) = PassbookDuplicateMatcher.resolveKeptAndDropped(first, second)
    return PassbookDuplicateCandidatePair(
        pairKey = PassbookDuplicateMatcher.canonicalDuplicatePairKey(kept.id, dropped.id),
        keptTransaction = kept,
        droppedTransaction = dropped,
        reason = PassbookDuplicateMatchReason.FUZZY_MATCH,
    )
}

@Suppress("LongParameterList")
internal fun executeLocalDuplicateMerge(
    firstId: String,
    secondId: String,
    allTransactions: List<FinancialTransaction>,
    manualCashExpenses: List<ManualCashExpense>,
    store: PassbookLocalMetadataStore,
    overrideStore: PassbookCategoryOverrideStore,
    onDeleteManualCashExpense: (String) -> Unit,
    feedbackId: Long,
): PassbookBulkActionFeedback? {
    val first = allTransactions.firstOrNull { it.id == firstId } ?: return null
    val second = allTransactions.firstOrNull { it.id == secondId } ?: return null
    if (!PassbookDuplicateMatcher.canBulkMergeTransactions(first, second)) return null
    val (kept, dropped) = PassbookDuplicateMatcher.resolveKeptAndDropped(first, second)
    val priorKeptAnnotation = store.annotations.value[kept.id]
    val priorDroppedAnnotation = store.annotations.value[dropped.id]
    val priorKeptOverride = overrideStore.keyOverrides.value[kept.id]
    val priorDroppedOverride = overrideStore.keyOverrides.value[dropped.id]
    val droppedManualExpense =
        if (dropped.id.startsWith(MANUAL_CASH_ID_PREFIX)) {
            manualCashExpenses.firstOrNull { it.id == dropped.id }
        } else {
            null
        }
    val mergedAnnotation =
        PassbookDuplicateMatcher.mergeTransactionAnnotations(
            keptTransactionId = kept.id,
            keptAnnotation = priorKeptAnnotation,
            droppedAnnotation = priorDroppedAnnotation,
            droppedManualExpense = droppedManualExpense,
            nowMillis = System.currentTimeMillis(),
        )
    persistMergedAnnotationLocally(kept.id, mergedAnnotation, store)
    val droppedCategoryOverride =
        priorDroppedOverride ?: droppedManualExpense?.category?.let(PassbookCategoryKey::of)
    if (priorKeptOverride == null && droppedCategoryOverride != null) {
        overrideStore.setCategoryKeyOverride(kept.id, droppedCategoryOverride)
    }
    store.recordMergedDuplicateLink(keptTransactionId = kept.id, droppedTransactionId = dropped.id)
    if (droppedManualExpense != null) {
        onDeleteManualCashExpense(droppedManualExpense.id)
    }
    return PassbookBulkActionFeedback(
        id = feedbackId,
        kind = PassbookBulkActionKind.Merged(affectedCount = 2),
        undoAction =
            PassbookBulkUndoAction.Merged(
                keptTransactionId = kept.id,
                droppedTransactionId = dropped.id,
                restoredManualCashExpense = droppedManualExpense,
                priorKeptAnnotation = priorKeptAnnotation,
                priorDroppedAnnotation = priorDroppedAnnotation,
                priorKeptCategoryKeyOverride = priorKeptOverride,
                priorDroppedCategoryKeyOverride = priorDroppedOverride,
            ),
    )
}

private fun persistMergedAnnotationLocally(
    keptId: String,
    mergedAnnotation: TransactionAnnotation?,
    store: PassbookLocalMetadataStore,
) {
    if (mergedAnnotation == null) return
    store.setAnnotation(
        transactionId = keptId,
        note = mergedAnnotation.note,
        tags = mergedAnnotation.tags,
        excludedFromSpend = mergedAnnotation.excludedFromSpend,
        personalSharePaise = mergedAnnotation.personalSharePaise,
        categorySplits = mergedAnnotation.categorySplits,
    )
    mergedAnnotation.billedInrOverridePaise?.let { billedInr ->
        store.setBilledInrOverride(keptId, billedInr)
    }
}

internal fun executeLocalDuplicateMergeUndo(
    undo: PassbookBulkUndoAction.Merged,
    store: PassbookLocalMetadataStore,
    overrideStore: PassbookCategoryOverrideStore,
    onSaveManualCashExpense: (ManualCashExpense) -> Unit,
) {
    store.removeMergedDuplicateLink(undo.droppedTransactionId)
    store.restoreAnnotations(
        linkedMapOf(
            undo.keptTransactionId to undo.priorKeptAnnotation,
            undo.droppedTransactionId to undo.priorDroppedAnnotation,
        ),
    )
    overrideStore.applyCategoryKeyOverrides(
        linkedMapOf(
            undo.keptTransactionId to undo.priorKeptCategoryKeyOverride,
            undo.droppedTransactionId to undo.priorDroppedCategoryKeyOverride,
        ),
    )
    undo.restoredManualCashExpense?.let(onSaveManualCashExpense)
}

@Suppress("LongParameterList", "LongMethod")
@Composable
internal fun PassbookBulkAndDuplicateModalsHost(
    isFinanceLocked: Boolean,
    selectedTransactionIds: Set<String>,
    showBulkCategorySheet: Boolean,
    onDismissBulkCategorySheet: () -> Unit,
    showBulkTagSheet: Boolean,
    onDismissBulkTagSheet: () -> Unit,
    customCategories: List<PassbookCustomCategory>,
    availableTags: List<String>,
    onBulkSetCategoryKeyOverride: ((Set<String>, PassbookCategoryKey?, String?) -> Unit)?,
    onBulkAddTags: ((Set<String>, List<String>) -> Unit)?,
    onApplyLocalBulkResult: (PassbookBulkActionKind, PassbookBulkUndoAction) -> Unit,
    showDuplicateReviewSheet: Boolean,
    onDismissDuplicateReviewSheet: () -> Unit,
    duplicateCandidatePairs: List<PassbookDuplicateCandidatePair>,
    bulkMergePreviewPair: PassbookDuplicateCandidatePair?,
    onDismissBulkMergePreview: () -> Unit,
    detailMergeTargetTransaction: FinancialTransaction?,
    onDismissDetailMergeTarget: () -> Unit,
    allTransactions: List<FinancialTransaction>,
    annotations: Map<String, TransactionAnnotation>,
    hideBalances: Boolean,
    onMergeDuplicateTransactions: (String, String) -> Unit,
    onDismissDuplicatePair: (String, String) -> Unit,
) {
    if (isFinanceLocked) return
    val context = androidx.compose.ui.platform.LocalContext.current

    if (showBulkCategorySheet && selectedTransactionIds.isNotEmpty()) {
        PassbookBulkCategorySheet(
            selectedCount = selectedTransactionIds.size,
            customCategories = customCategories,
            onSelectCategory = { categoryKey, categoryLabel ->
                val targetIds = selectedTransactionIds
                onDismissBulkCategorySheet()
                if (onBulkSetCategoryKeyOverride != null) {
                    onBulkSetCategoryKeyOverride(targetIds, categoryKey, categoryLabel)
                } else {
                    val store = PassbookCategoryOverrideStoreRegistry.getOrCreate(context)
                    val prior = targetIds.associateWith { store.keyOverrides.value[it] }
                    store.setCategoryKeyOverrides(targetIds, categoryKey)
                    onApplyLocalBulkResult(
                        PassbookBulkActionKind.Recategorized(targetIds.size, categoryLabel),
                        PassbookBulkUndoAction.CategoryOverrides(prior),
                    )
                }
            },
            onDismiss = onDismissBulkCategorySheet,
        )
    }

    if (showBulkTagSheet && selectedTransactionIds.isNotEmpty()) {
        PassbookBulkTagSheet(
            selectedCount = selectedTransactionIds.size,
            availableTags = availableTags,
            onApplyTags = { parsedTags ->
                val targetIds = selectedTransactionIds
                onDismissBulkTagSheet()
                if (onBulkAddTags != null) {
                    onBulkAddTags(targetIds, parsedTags)
                } else {
                    val store = PassbookLocalMetadataStoreRegistry.getOrCreate(context)
                    val prior = targetIds.associateWith { store.annotations.value[it] }
                    store.batchUpdateAnnotations(
                        transactionIds = targetIds,
                        tagsToAppend = parsedTags,
                    )
                    onApplyLocalBulkResult(
                        PassbookBulkActionKind.Tagged(
                            affectedCount = targetIds.size,
                            tagSummary = formatTransactionTags(parsedTags),
                        ),
                        PassbookBulkUndoAction.Annotations(prior),
                    )
                }
            },
            onDismiss = onDismissBulkTagSheet,
        )
    }

    PassbookDuplicateModalsHost(
        isFinanceLocked = false,
        showDuplicateReviewSheet = showDuplicateReviewSheet,
        onDismissDuplicateReviewSheet = onDismissDuplicateReviewSheet,
        duplicateCandidatePairs = duplicateCandidatePairs,
        bulkMergePreviewPair = bulkMergePreviewPair,
        onDismissBulkMergePreview = onDismissBulkMergePreview,
        detailMergeTargetTransaction = detailMergeTargetTransaction,
        onDismissDetailMergeTarget = onDismissDetailMergeTarget,
        allTransactions = allTransactions,
        annotations = annotations,
        hideBalances = hideBalances,
        onMergeDuplicateTransactions = onMergeDuplicateTransactions,
        onDismissDuplicatePair = onDismissDuplicatePair,
    )
}

@Suppress("LongParameterList")
@Composable
internal fun PassbookDuplicateModalsHost(
    isFinanceLocked: Boolean,
    showDuplicateReviewSheet: Boolean,
    onDismissDuplicateReviewSheet: () -> Unit,
    duplicateCandidatePairs: List<PassbookDuplicateCandidatePair>,
    bulkMergePreviewPair: PassbookDuplicateCandidatePair?,
    onDismissBulkMergePreview: () -> Unit,
    detailMergeTargetTransaction: FinancialTransaction?,
    onDismissDetailMergeTarget: () -> Unit,
    allTransactions: List<FinancialTransaction>,
    annotations: Map<String, TransactionAnnotation>,
    hideBalances: Boolean,
    onMergeDuplicateTransactions: (String, String) -> Unit,
    onDismissDuplicatePair: (String, String) -> Unit,
) {
    if (isFinanceLocked) return
    if (showDuplicateReviewSheet) {
        if (duplicateCandidatePairs.isEmpty()) {
            androidx.compose.runtime.LaunchedEffect(Unit) {
                onDismissDuplicateReviewSheet()
            }
        } else {
            PassbookDuplicateReviewSheet(
                pairs = duplicateCandidatePairs,
                annotations = annotations,
                hideBalances = hideBalances,
                onMergePair = onMergeDuplicateTransactions,
                onDismissPair = onDismissDuplicatePair,
                onDismissSheet = onDismissDuplicateReviewSheet,
            )
        }
    }

    if (bulkMergePreviewPair != null) {
        PassbookDuplicateReviewSheet(
            pairs = listOf(bulkMergePreviewPair),
            annotations = annotations,
            hideBalances = hideBalances,
            onMergePair = { keptId, droppedId ->
                onDismissBulkMergePreview()
                onMergeDuplicateTransactions(keptId, droppedId)
            },
            onDismissPair = { _, _ -> onDismissBulkMergePreview() },
            onDismissSheet = onDismissBulkMergePreview,
            showDismissPairAction = false,
        )
    }

    if (detailMergeTargetTransaction != null) {
        val mergeCandidates by produceState<List<PassbookDetailMergeCandidate>?>(
            initialValue = null,
            key1 = detailMergeTargetTransaction,
            key2 = allTransactions,
        ) {
            value =
                withContext(Dispatchers.Default) {
                    PassbookDuplicateMatcher.findMergeCandidatesForTransaction(
                        target = detailMergeTargetTransaction,
                        allTransactions = allTransactions,
                    )
                }
        }
        PassbookDetailMergeCandidateSheet(
            candidates = mergeCandidates,
            hideBalances = hideBalances,
            onSelectCandidate = { candidateTxn ->
                onDismissDetailMergeTarget()
                onMergeDuplicateTransactions(detailMergeTargetTransaction.id, candidateTxn.id)
            },
            onDismiss = onDismissDetailMergeTarget,
        )
    }
}
