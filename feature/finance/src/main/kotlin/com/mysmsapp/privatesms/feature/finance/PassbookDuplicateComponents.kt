@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveEqualButtonRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveLayoutDefaults
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.component.contextualActionSemantics
import com.mysmsapp.privatesms.core.designsystem.component.shouldReflowAdaptiveLayout
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
internal fun PassbookDuplicateReviewBanner(
    candidateCount: Int,
    onReviewClick: () -> Unit,
    onDismissClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val reflow =
            shouldReflowAdaptiveLayout(
                maxWidth = maxWidth,
                fontScale = fontScale,
            )
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.secondaryContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .testTag(PassbookBulkSelectionTestTags.DUPLICATE_BANNER),
        ) {
            if (reflow) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.MergeType,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(20.dp),
                        )
                        DuplicateReviewBannerCopy(
                            candidateCount = candidateCount,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    AdaptiveActionRow(modifier = Modifier.fillMaxWidth()) {
                        DuplicateReviewBannerActions(
                            onReviewClick = onReviewClick,
                            onDismissClick = onDismissClick,
                        )
                    }
                }
            } else {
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
                    DuplicateReviewBannerCopy(
                        candidateCount = candidateCount,
                        modifier = Modifier.weight(1f),
                    )
                    DuplicateReviewBannerActions(
                        onReviewClick = onReviewClick,
                        onDismissClick = onDismissClick,
                    )
                }
            }
        }
    }
}

@Composable
private fun DuplicateReviewBannerCopy(
    candidateCount: Int,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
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
}

@Composable
private fun DuplicateReviewBannerActions(
    onReviewClick: () -> Unit,
    onDismissClick: () -> Unit,
) {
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

@Immutable
private data class DuplicatePairCardLayout(
    val reflowCards: Boolean,
    val availableWidth: Dp,
)

@Immutable
private data class DetailMergeCandidateCardLayout(
    val reflow: Boolean,
    val merchantMaxLines: Int,
    val merchantOverflow: TextOverflow,
)

@Suppress("LongParameterList", "LongMethod")
@Composable
internal fun PassbookDuplicateReviewSheet(
    pairs: List<PassbookDuplicateCandidatePair>,
    annotations: Map<String, TransactionAnnotation>,
    hideBalances: Boolean,
    showDismissPairAction: Boolean = true,
    onMergePair: (keptId: String, droppedId: String) -> Unit,
    onDismissPair: (firstId: String, secondId: String) -> Unit,
    onDismissSheet: () -> Unit,
    activeMergeFeedback: PassbookBulkActionFeedback? = null,
    onUndoMerge: ((PassbookBulkUndoAction.Merged) -> Unit)? = null,
    onDismissMergeFeedback: ((Long) -> Unit)? = null,
    mergeErrorMessage: String? = null,
    onDismissMergeError: (() -> Unit)? = null,
    mergedDuplicateEntries: List<PassbookMergedDuplicateEntry> = emptyList(),
    onUnmergeDuplicateLink: ((String) -> Unit)? = null,
) {
    val resources = androidx.compose.ui.platform.LocalResources.current
    val fontScale = LocalDensity.current.fontScale
    val locale = LocalLocale.current.platformLocale
    val mergeUndoAction = activeMergeFeedback?.undoAction as? PassbookBulkUndoAction.Merged
    val showUndoBanner = activeMergeFeedback != null && mergeUndoAction != null && onUndoMerge != null
    val showMergedSection =
        showDismissPairAction && mergedDuplicateEntries.isNotEmpty() && onUnmergeDuplicateLink != null

    MySmsModalBottomSheet(
        onDismissRequest = onDismissSheet,
        allowScrimDismiss = true,
        includeImeInsets = true,
        testTag = PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_SHEET,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        scrollable = false,
    ) {
        SheetFlagSecureEffect()
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val contentWidth = (maxWidth - 32.dp).coerceAtLeast(0.dp)
            val cardInnerWidth = (contentWidth - 24.dp).coerceAtLeast(0.dp)
            val pairCardLayout =
                DuplicatePairCardLayout(
                    reflowCards =
                        shouldReflowAdaptiveLayout(
                            maxWidth = cardInnerWidth,
                            fontScale = fontScale,
                        ),
                    availableWidth = cardInnerWidth,
                )
            val mergedRowLayout =
                computeMergedDuplicateRowLayout(
                    availableWidth = cardInnerWidth,
                    fontScale = fontScale,
                )

            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(
                    key = "duplicate_review_header",
                    contentType = "header",
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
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
                    }
                }
                if (mergeErrorMessage != null) {
                    item(
                        key = "duplicate_review_error_banner",
                        contentType = "error_banner",
                    ) {
                        DuplicateReviewErrorBanner(
                            message = mergeErrorMessage,
                            onDismissClick = { onDismissMergeError?.invoke() },
                        )
                    }
                }
                if (showUndoBanner) {
                    val feedback = activeMergeFeedback
                    val undoAction = mergeUndoAction
                    item(
                        key = "duplicate_review_undo_banner",
                        contentType = "undo_banner",
                    ) {
                        DuplicateReviewUndoBanner(
                            message = formatBulkActionSnackbarMessage(resources, feedback.kind),
                            onUndoClick = { onUndoMerge(undoAction) },
                            onDismissClick = { onDismissMergeFeedback?.invoke(feedback.id) },
                        )
                    }
                }
                if (pairs.isEmpty() && !showMergedSection) {
                    item(
                        key = "duplicate_review_empty",
                        contentType = "empty_state",
                    ) {
                        Text(
                            text = stringResource(R.string.passbook_duplicate_review_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    items(
                        items = pairs,
                        key = { pair -> "duplicate_pair_${pair.pairKey}" },
                        contentType = { "duplicate_pair_card" },
                    ) { pair ->
                        DuplicatePairComparisonCard(
                            pair = pair,
                            keptAnnotation = annotations[pair.keptTransaction.id],
                            droppedAnnotation = annotations[pair.droppedTransaction.id],
                            hideBalances = hideBalances,
                            showDismissPairAction = showDismissPairAction,
                            cardLayout = pairCardLayout,
                            locale = locale,
                            onMergeClick = {
                                onMergePair(pair.keptTransaction.id, pair.droppedTransaction.id)
                            },
                            onNotDuplicateClick = {
                                onDismissPair(pair.keptTransaction.id, pair.droppedTransaction.id)
                            },
                        )
                    }
                }
                if (showMergedSection) {
                    if (pairs.isNotEmpty()) {
                        item(
                            key = "merged_duplicates_divider",
                            contentType = "divider",
                        ) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        }
                    }
                    mergedDuplicatesRecoveryItems(
                        entries = mergedDuplicateEntries,
                        hideBalances = hideBalances,
                        rowLayout = mergedRowLayout,
                        locale = locale,
                        onUnmergeDuplicateLink = onUnmergeDuplicateLink,
                    )
                }
                item(
                    key = "duplicate_review_footer",
                    contentType = "footer",
                ) {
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
    cardLayout: DuplicatePairCardLayout,
    locale: Locale,
    onMergeClick: () -> Unit,
    onNotDuplicateClick: () -> Unit,
) {
    val keepBadge = stringResource(R.string.passbook_duplicate_keep_badge)
    val droppedBadge =
        stringResource(
            if (isManualCashTransaction(pair.droppedTransaction)) {
                R.string.passbook_duplicate_remove_manual_badge
            } else {
                R.string.passbook_duplicate_hide_secondary_badge
            },
        )
    val mergeCtaLabel = stringResource(R.string.passbook_duplicate_merge_cta)
    val notDuplicateCtaLabel = stringResource(R.string.passbook_duplicate_not_duplicate_cta)
    val keptSourceLabel = resolveDuplicateSourceLabel(pair.keptTransaction)
    val droppedSourceLabel = resolveDuplicateSourceLabel(pair.droppedTransaction)
    val keptFormattedDate =
        remember(pair.keptTransaction.occurredAtEpochMillis, locale) {
            PassbookDateFormatters.formatDayMonth(pair.keptTransaction.occurredAtEpochMillis, locale = locale)
        }
    val droppedFormattedDate =
        remember(pair.droppedTransaction.occurredAtEpochMillis, locale) {
            PassbookDateFormatters.formatDayMonth(pair.droppedTransaction.occurredAtEpochMillis, locale = locale)
        }
    val pairActionContext =
        remember(
            pair.keptTransaction.merchantDisplayName,
            pair.keptTransaction.merchantRaw,
            keptFormattedDate,
            keptSourceLabel,
            droppedSourceLabel,
        ) {
            buildDuplicatePairActionContext(
                keptTransaction = pair.keptTransaction,
                formattedDate = keptFormattedDate,
                keptSource = keptSourceLabel,
                droppedSource = droppedSourceLabel,
            )
        }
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
            if (cardLayout.reflowCards) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DuplicateTransactionSideCard(
                        badgeText = keepBadge,
                        sourceLabel = keptSourceLabel,
                        formattedDate = keptFormattedDate,
                        isPrimary = true,
                        transaction = pair.keptTransaction,
                        annotation = keptAnnotation,
                        hideBalances = hideBalances,
                        availableWidth = cardLayout.availableWidth,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    DuplicateTransactionSideCard(
                        badgeText = droppedBadge,
                        sourceLabel = droppedSourceLabel,
                        formattedDate = droppedFormattedDate,
                        isPrimary = false,
                        transaction = pair.droppedTransaction,
                        annotation = droppedAnnotation,
                        hideBalances = hideBalances,
                        availableWidth = cardLayout.availableWidth,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DuplicateTransactionSideCard(
                        badgeText = keepBadge,
                        sourceLabel = keptSourceLabel,
                        formattedDate = keptFormattedDate,
                        isPrimary = true,
                        transaction = pair.keptTransaction,
                        annotation = keptAnnotation,
                        hideBalances = hideBalances,
                        availableWidth = cardLayout.availableWidth,
                        modifier = Modifier.weight(1f),
                    )
                    DuplicateTransactionSideCard(
                        badgeText = droppedBadge,
                        sourceLabel = droppedSourceLabel,
                        formattedDate = droppedFormattedDate,
                        isPrimary = false,
                        transaction = pair.droppedTransaction,
                        annotation = droppedAnnotation,
                        hideBalances = hideBalances,
                        availableWidth = cardLayout.availableWidth,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Text(
                text = stringResource(R.string.passbook_duplicate_golden_safety_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (isManualCashTransaction(pair.droppedTransaction)) {
                Text(
                    text = stringResource(R.string.passbook_duplicate_manual_removal_undo_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag(PassbookBulkSelectionTestTags.MANUAL_REMOVAL_WARNING),
                )
            }
            if (showDismissPairAction) {
                AdaptiveEqualButtonRow(
                    firstButton = { buttonModifier, _ ->
                        Button(
                            onClick = onMergeClick,
                            shape = CircleShape,
                            modifier =
                                buttonModifier
                                    .contextualActionSemantics(
                                        visibleLabel = mergeCtaLabel,
                                        context = pairActionContext,
                                    ).testTag(
                                        PassbookBulkSelectionTestTags.duplicateReviewMergeButtonTag(pair.pairKey),
                                    ),
                        ) {
                            Text(mergeCtaLabel)
                        }
                    },
                    secondButton = { buttonModifier, _ ->
                        OutlinedButton(
                            onClick = onNotDuplicateClick,
                            shape = CircleShape,
                            modifier =
                                buttonModifier
                                    .contextualActionSemantics(
                                        visibleLabel = notDuplicateCtaLabel,
                                        context = pairActionContext,
                                    ).testTag(
                                        PassbookBulkSelectionTestTags.duplicateReviewDismissButtonTag(pair.pairKey),
                                    ),
                        ) {
                            Text(notDuplicateCtaLabel)
                        }
                    },
                )
            } else {
                Button(
                    onClick = onMergeClick,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .contextualActionSemantics(
                                visibleLabel = mergeCtaLabel,
                                context = pairActionContext,
                            ).testTag(PassbookBulkSelectionTestTags.duplicateReviewMergeButtonTag(pair.pairKey)),
                ) {
                    Text(mergeCtaLabel)
                }
            }
        }
    }
}

private fun buildDuplicatePairActionContext(
    keptTransaction: FinancialTransaction,
    formattedDate: String,
    keptSource: String,
    droppedSource: String,
): String {
    val merchant = keptTransaction.merchantDisplayName.ifBlank { keptTransaction.merchantRaw }
    return listOf(merchant, formattedDate, keptSource, droppedSource)
        .filter { it.isNotBlank() }
        .distinct()
        .joinToString(", ")
}

@Suppress("LongParameterList")
@Composable
private fun DuplicateTransactionSideCard(
    badgeText: String,
    sourceLabel: String,
    formattedDate: String,
    isPrimary: Boolean,
    transaction: FinancialTransaction,
    annotation: TransactionAnnotation?,
    hideBalances: Boolean,
    modifier: Modifier = Modifier,
    availableWidth: Dp = AdaptiveLayoutDefaults.REFLOW_MIN_WIDTH,
) {
    val fontScale = LocalDensity.current.fontScale
    val containerColor =
        if (isPrimary) {
            LocalPrivateSmsExtendedColors.current.selectedSurface.container
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        }
    val merchantMaxLines =
        adaptiveMaxLines(
            fontScale = fontScale,
            availableWidth = availableWidth,
            standardMaxLines = 2,
        )
    val institutionMaxLines =
        adaptiveMaxLines(
            fontScale = fontScale,
            availableWidth = availableWidth,
            standardMaxLines = 1,
        )
    val textOverflow =
        adaptiveTextOverflow(
            fontScale = fontScale,
            availableWidth = availableWidth,
        )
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
                text = sourceLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = transaction.merchantDisplayName.ifBlank { transaction.merchantRaw },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = merchantMaxLines,
                overflow = textOverflow,
            )
            PassbookMaskedAmountText(
                paise = transaction.amountPaise,
                hideBalances = hideBalances,
                currencyCode = transaction.currencyCode,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = formattedDate,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (transaction.last4.isNotBlank() && transaction.last4 != PassbookDuplicateMatcher.UNKNOWN_LAST4) {
                Text(
                    text = "${transaction.institution} ••${transaction.last4}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = institutionMaxLines,
                    overflow = textOverflow,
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

@Suppress("LongMethod")
@Composable
internal fun PassbookDetailMergeCandidateSheet(
    candidates: List<PassbookDetailMergeCandidate>?,
    hideBalances: Boolean,
    onSelectCandidate: (FinancialTransaction) -> Unit,
    onDismiss: () -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale
    val locale = LocalLocale.current.platformLocale

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        allowScrimDismiss = true,
        includeImeInsets = true,
        testTag = PassbookBulkSelectionTestTags.DETAIL_MERGE_SHEET,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        scrollable = false,
    ) {
        SheetFlagSecureEffect()
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val contentWidth = (maxWidth - 32.dp).coerceAtLeast(0.dp)
            val cardLayout =
                DetailMergeCandidateCardLayout(
                    reflow =
                        shouldReflowAdaptiveLayout(
                            maxWidth = contentWidth,
                            fontScale = fontScale,
                        ),
                    merchantMaxLines =
                        adaptiveMaxLines(
                            fontScale = fontScale,
                            availableWidth = contentWidth,
                            standardMaxLines = 1,
                        ),
                    merchantOverflow =
                        adaptiveTextOverflow(
                            fontScale = fontScale,
                            availableWidth = contentWidth,
                        ),
                )

            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(
                    key = "detail_merge_header",
                    contentType = "header",
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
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
                    }
                }
                when {
                    candidates == null -> Unit
                    candidates.isEmpty() -> {
                        item(
                            key = "detail_merge_empty",
                            contentType = "empty_state",
                        ) {
                            Text(
                                text = stringResource(R.string.passbook_detail_merge_no_candidates),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    else -> {
                        itemsIndexed(
                            items = candidates,
                            key = { _, candidate -> "detail_merge_candidate_${candidate.transaction.id}" },
                            contentType = { _, _ -> "detail_merge_candidate_card" },
                        ) { index, candidate ->
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                DetailMergeCandidateCard(
                                    candidate = candidate,
                                    hideBalances = hideBalances,
                                    cardLayout = cardLayout,
                                    locale = locale,
                                    onSelectCandidate = onSelectCandidate,
                                )
                                if (index < candidates.lastIndex) {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                }
                            }
                        }
                    }
                }
                item(
                    key = "detail_merge_footer",
                    contentType = "footer",
                ) {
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
    }
}

@Composable
private fun DetailMergeCandidateCard(
    candidate: PassbookDetailMergeCandidate,
    hideBalances: Boolean,
    cardLayout: DetailMergeCandidateCardLayout,
    locale: Locale,
    onSelectCandidate: (FinancialTransaction) -> Unit,
) {
    val txn = candidate.transaction
    val merchant = txn.merchantDisplayName.ifBlank { txn.merchantRaw }
    val formattedDate =
        remember(txn.occurredAtEpochMillis, locale) {
            PassbookDateFormatters.formatDayMonth(txn.occurredAtEpochMillis, locale = locale)
        }
    val amountDisplay =
        passbookMaskedAmountDisplay(
            paise = txn.amountPaise,
            hideBalances = hideBalances,
            currencyCode = txn.currencyCode,
        )
    val sourceText = resolveDuplicateSourceLabel(txn)
    val fuzzyMatchBadge = stringResource(R.string.passbook_detail_merge_fuzzy_match_badge)
    val matchText =
        remember(candidate.isFuzzyMatch, sourceText, fuzzyMatchBadge) {
            if (candidate.isFuzzyMatch) {
                "$sourceText · $fuzzyMatchBadge"
            } else {
                sourceText
            }
        }
    val mergeCtaLabel = stringResource(R.string.passbook_duplicate_merge_cta)
    val candidateActionContext =
        remember(merchant, formattedDate, sourceText) {
            listOf(merchant, formattedDate, sourceText)
                .filter { it.isNotBlank() }
                .joinToString(", ")
        }

    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (cardLayout.reflow) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = merchant,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = cardLayout.merchantMaxLines,
                        overflow = cardLayout.merchantOverflow,
                    )
                    PassbookMaskedText(
                        visualText = "${amountDisplay.visualText} · $formattedDate",
                        spokenText = "${amountDisplay.spokenText}, $formattedDate",
                        isMasked = hideBalances,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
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
                            .fillMaxWidth()
                            .contextualActionSemantics(
                                visibleLabel = mergeCtaLabel,
                                context = candidateActionContext,
                            ).testTag(PassbookBulkSelectionTestTags.detailMergeCandidateTag(txn.id)),
                ) {
                    Text(mergeCtaLabel)
                }
            }
        } else {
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
                        text = merchant,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = cardLayout.merchantMaxLines,
                        overflow = cardLayout.merchantOverflow,
                    )
                    PassbookMaskedText(
                        visualText = "${amountDisplay.visualText} · $formattedDate",
                        spokenText = "${amountDisplay.spokenText}, $formattedDate",
                        isMasked = hideBalances,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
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
                            .contextualActionSemantics(
                                visibleLabel = mergeCtaLabel,
                                context = candidateActionContext,
                            ).testTag(PassbookBulkSelectionTestTags.detailMergeCandidateTag(txn.id)),
                ) {
                    Text(mergeCtaLabel)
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
    activeMergeFeedback: PassbookBulkActionFeedback? = null,
    onUndoMerge: ((PassbookBulkUndoAction.Merged) -> Unit)? = null,
    onDismissMergeFeedback: ((Long) -> Unit)? = null,
    mergeErrorMessage: String? = null,
    onDismissMergeError: (() -> Unit)? = null,
    mergedDuplicateEntries: List<PassbookMergedDuplicateEntry> = emptyList(),
    onUnmergeDuplicateLink: ((String) -> Unit)? = null,
    onOpenDetailMergePreview: ((String, String) -> Unit)? = null,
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
        activeMergeFeedback = activeMergeFeedback,
        onUndoMerge = onUndoMerge,
        onDismissMergeFeedback = onDismissMergeFeedback,
        mergeErrorMessage = mergeErrorMessage,
        onDismissMergeError = onDismissMergeError,
        mergedDuplicateEntries = mergedDuplicateEntries,
        onUnmergeDuplicateLink = onUnmergeDuplicateLink,
        onOpenDetailMergePreview = onOpenDetailMergePreview,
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
    activeMergeFeedback: PassbookBulkActionFeedback? = null,
    onUndoMerge: ((PassbookBulkUndoAction.Merged) -> Unit)? = null,
    onDismissMergeFeedback: ((Long) -> Unit)? = null,
    mergeErrorMessage: String? = null,
    onDismissMergeError: (() -> Unit)? = null,
    mergedDuplicateEntries: List<PassbookMergedDuplicateEntry> = emptyList(),
    onUnmergeDuplicateLink: ((String) -> Unit)? = null,
    onOpenDetailMergePreview: ((String, String) -> Unit)? = null,
) {
    if (isFinanceLocked) return
    if (showDuplicateReviewSheet) {
        if (duplicateCandidatePairs.isEmpty() && mergedDuplicateEntries.isEmpty()) {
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
                activeMergeFeedback = activeMergeFeedback,
                onUndoMerge = onUndoMerge,
                onDismissMergeFeedback = onDismissMergeFeedback,
                mergeErrorMessage = mergeErrorMessage,
                onDismissMergeError = onDismissMergeError,
                mergedDuplicateEntries = mergedDuplicateEntries,
                onUnmergeDuplicateLink = onUnmergeDuplicateLink,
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
            mergeErrorMessage = mergeErrorMessage,
            onDismissMergeError = onDismissMergeError,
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
                if (onOpenDetailMergePreview != null) {
                    onOpenDetailMergePreview(detailMergeTargetTransaction.id, candidateTxn.id)
                } else {
                    onMergeDuplicateTransactions(detailMergeTargetTransaction.id, candidateTxn.id)
                }
            },
            onDismiss = onDismissDetailMergeTarget,
        )
    }
}
