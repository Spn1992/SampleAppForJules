package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.disclosureState
import kotlin.math.abs

@Stable
internal class PassbookCategorySplitDraftLeg(
    val id: Int,
    initialCategoryKey: PassbookCategoryKey,
    val amountState: PassbookPrivacyAmountState,
    initialNote: String = "",
) {
    var categoryKey: PassbookCategoryKey by mutableStateOf(initialCategoryKey)
    var note: String by mutableStateOf(initialNote)
    var isCategoryPickerExpanded: Boolean by mutableStateOf(false)
}

internal enum class PassbookCategorySplitValidationError {
    MIN_LEGS,
    INVALID_AMOUNT,
    TOTAL_MISMATCH,
}

internal data class PassbookCategorySplitValidationResult(
    val resolvedSplits: List<TransactionCategorySplit>,
    val remainingPaise: Long,
    val error: PassbookCategorySplitValidationError?,
) {
    val isValid: Boolean
        get() = error == null
}

internal fun validateCategorySplitDraft(
    isSplitModeActive: Boolean,
    legs: List<PassbookCategorySplitDraftLeg>,
    targetEffectiveSpendPaise: Long,
): PassbookCategorySplitValidationResult {
    if (!isSplitModeActive) {
        return PassbookCategorySplitValidationResult(
            resolvedSplits = emptyList(),
            remainingPaise = 0L,
            error = null,
        )
    }
    var allocated = 0L
    var hasInvalidAmount = false
    val resolved = ArrayList<TransactionCategorySplit>(legs.size)
    for (leg in legs) {
        val paise = leg.amountState.resolveRequiredPaise()
        if (paise == null || paise <= 0L) {
            hasInvalidAmount = true
        } else {
            allocated += paise
            resolved.add(
                TransactionCategorySplit(
                    categoryKey = leg.categoryKey,
                    amountPaise = paise,
                    note = leg.note.trim(),
                ),
            )
        }
    }
    val remaining = targetEffectiveSpendPaise - allocated
    val error =
        when {
            legs.size < 2 -> PassbookCategorySplitValidationError.MIN_LEGS
            hasInvalidAmount -> PassbookCategorySplitValidationError.INVALID_AMOUNT
            remaining != 0L -> PassbookCategorySplitValidationError.TOTAL_MISMATCH
            else -> null
        }
    return PassbookCategorySplitValidationResult(
        resolvedSplits = if (error == null) resolved else emptyList(),
        remainingPaise = remaining,
        error = error,
    )
}

internal enum class PassbookCategorySplitReconciliationStatus {
    UNCHANGED,
    RESCALED,
    CLEARED,
}

internal data class PassbookCategorySplitReconciliationResult(
    val categorySplits: List<TransactionCategorySplit>,
    val status: PassbookCategorySplitReconciliationStatus,
)

internal fun computeTargetEffectiveSpendPaise(
    transactionAmountPaise: Long,
    excludedFromSpend: Boolean,
    personalSharePaise: Long?,
    linkedRefundPaise: Long,
): Long {
    if (excludedFromSpend || transactionAmountPaise <= 0L) return 0L
    val baseSpend =
        personalSharePaise?.coerceIn(1L, transactionAmountPaise)
            ?: transactionAmountPaise
    val cappedRefund = linkedRefundPaise.coerceIn(0L, baseSpend)
    return (baseSpend - cappedRefund).coerceAtLeast(0L)
}

internal fun reconcileCategorySplitsForEffectiveSpend(
    existingCategorySplits: List<TransactionCategorySplit>,
    targetEffectiveSpendPaise: Long,
): PassbookCategorySplitReconciliationResult {
    if (existingCategorySplits.isEmpty()) {
        return PassbookCategorySplitReconciliationResult(
            categorySplits = emptyList(),
            status = PassbookCategorySplitReconciliationStatus.UNCHANGED,
        )
    }
    if (existingCategorySplits.size < 2 || targetEffectiveSpendPaise < 2L) {
        return PassbookCategorySplitReconciliationResult(
            categorySplits = emptyList(),
            status = PassbookCategorySplitReconciliationStatus.CLEARED,
        )
    }
    val allPositive = existingCategorySplits.all { it.amountPaise > 0L }
    val currentSum = existingCategorySplits.sumOf { it.amountPaise }
    if (allPositive && currentSum == targetEffectiveSpendPaise) {
        return PassbookCategorySplitReconciliationResult(
            categorySplits = existingCategorySplits,
            status = PassbookCategorySplitReconciliationStatus.UNCHANGED,
        )
    }
    val weights = existingCategorySplits.map { it.amountPaise.coerceAtLeast(0L) }
    val distributed =
        PassbookBillSplitCalculator.distributeByWeights(
            targetTotal = targetEffectiveSpendPaise,
            weights = weights,
        )
    val rescaledPositiveLegs =
        existingCategorySplits
            .mapIndexedNotNull { index, split ->
                val scaledAmount = distributed.getOrElse(index) { 0L }
                if (scaledAmount > 0L) split.copy(amountPaise = scaledAmount) else null
            }
    if (rescaledPositiveLegs.size < 2) {
        return PassbookCategorySplitReconciliationResult(
            categorySplits = emptyList(),
            status = PassbookCategorySplitReconciliationStatus.CLEARED,
        )
    }
    val status =
        if (rescaledPositiveLegs == existingCategorySplits) {
            PassbookCategorySplitReconciliationStatus.UNCHANGED
        } else {
            PassbookCategorySplitReconciliationStatus.RESCALED
        }
    return PassbookCategorySplitReconciliationResult(
        categorySplits = rescaledPositiveLegs,
        status = status,
    )
}

internal fun pickDefaultSecondSplitCategory(firstKey: PassbookCategoryKey): PassbookCategoryKey =
    if (firstKey == PassbookCategoryKey.of(PassbookExpenseCategory.OTHER)) {
        PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING)
    } else {
        PassbookCategoryKey.of(PassbookExpenseCategory.OTHER)
    }

@Suppress("LongMethod", "LongParameterList")
@Composable
internal fun PassbookCategorySplitEditor(
    legs: List<PassbookCategorySplitDraftLeg>,
    validation: PassbookCategorySplitValidationResult,
    targetEffectiveSpendPaise: Long,
    currencyCode: String,
    customCategories: List<PassbookCustomCategory>,
    isEffectivelyMasked: Boolean,
    onAddLeg: () -> Unit,
    onRemoveLeg: (Int) -> Unit,
    onClearSplits: () -> Unit,
) {
    val customCategoriesById = customCategories.associateBy { it.id }
    val targetDisplay =
        passbookMaskedAmountDisplay(
            paise = targetEffectiveSpendPaise,
            hideBalances = isEffectivelyMasked,
            currencyCode = currencyCode,
        )
    val remainingAbsDisplay =
        passbookMaskedAmountDisplay(
            paise = abs(validation.remainingPaise),
            hideBalances = isEffectivelyMasked,
            currencyCode = currencyCode,
        )
    val currencySymbol = InrCurrencyFormatter.currencySymbolOrPrefix(currencyCode)

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("detail_category_splits_editor"),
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
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionHeader(
                    title = stringResource(R.string.passbook_detail_split_categories_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                TextButton(
                    onClick = onClearSplits,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("detail_category_splits_clear_button"),
                ) {
                    Text(
                        text = stringResource(R.string.passbook_detail_split_categories_clear),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                PassbookMaskedText(
                    visualText =
                        stringResource(
                            R.string.passbook_detail_split_categories_target_label,
                            targetDisplay.visualText,
                        ),
                    spokenText =
                        stringResource(
                            R.string.passbook_detail_split_categories_target_label,
                            targetDisplay.spokenText,
                        ),
                    isMasked = isEffectivelyMasked,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("detail_category_splits_target_text"),
                )
                val (remainingVisual, remainingSpoken, remainingColor) =
                    when {
                        validation.remainingPaise > 0L ->
                            Triple(
                                stringResource(
                                    R.string.passbook_detail_split_categories_remaining_label,
                                    remainingAbsDisplay.visualText,
                                ),
                                stringResource(
                                    R.string.passbook_detail_split_categories_remaining_label,
                                    remainingAbsDisplay.spokenText,
                                ),
                                MaterialTheme.colorScheme.primary,
                            )
                        validation.remainingPaise < 0L ->
                            Triple(
                                stringResource(
                                    R.string.passbook_detail_split_categories_over_label,
                                    remainingAbsDisplay.visualText,
                                ),
                                stringResource(
                                    R.string.passbook_detail_split_categories_over_label,
                                    remainingAbsDisplay.spokenText,
                                ),
                                MaterialTheme.colorScheme.error,
                            )
                        else -> {
                            val balanced = stringResource(R.string.passbook_detail_split_categories_balanced_label)
                            Triple(balanced, balanced, MaterialTheme.colorScheme.primary)
                        }
                    }
                PassbookMaskedText(
                    visualText = remainingVisual,
                    spokenText = remainingSpoken,
                    isMasked = isEffectivelyMasked && validation.remainingPaise != 0L,
                    style = MaterialTheme.typography.labelMedium,
                    color = remainingColor,
                    modifier =
                        Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("detail_category_splits_remaining_text"),
                )
            }

            legs.forEachIndexed { index, leg ->
                PassbookCategorySplitLegCard(
                    index = index,
                    leg = leg,
                    currencySymbol = currencySymbol,
                    customCategories = customCategories,
                    customCategoriesById = customCategoriesById,
                    canRemove = legs.size > 2,
                    onRemove = { onRemoveLeg(index) },
                )
            }

            OutlinedButton(
                onClick = onAddLeg,
                shape = CircleShape,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("detail_category_splits_add_leg_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Add,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.passbook_detail_split_categories_add_leg),
                    modifier = Modifier.padding(start = 6.dp),
                )
            }

            if (validation.error != null) {
                val (errorVisual, errorSpoken) =
                    when (validation.error) {
                        PassbookCategorySplitValidationError.MIN_LEGS -> {
                            val msg = stringResource(R.string.passbook_detail_split_error_min_legs)
                            msg to msg
                        }
                        PassbookCategorySplitValidationError.INVALID_AMOUNT -> {
                            val msg = stringResource(R.string.passbook_detail_split_error_invalid_amount)
                            msg to msg
                        }
                        PassbookCategorySplitValidationError.TOTAL_MISMATCH ->
                            stringResource(
                                R.string.passbook_detail_split_error_total_mismatch,
                                targetDisplay.visualText,
                            ) to
                                stringResource(
                                    R.string.passbook_detail_split_error_total_mismatch,
                                    targetDisplay.spokenText,
                                )
                    }
                PassbookMaskedText(
                    visualText = errorVisual,
                    spokenText = errorSpoken,
                    isMasked =
                        isEffectivelyMasked &&
                            validation.error == PassbookCategorySplitValidationError.TOTAL_MISMATCH,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier =
                        Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("detail_category_splits_error"),
                )
            }
        }
    }
}

@Suppress("LongMethod", "LongParameterList")
@Composable
private fun PassbookCategorySplitLegCard(
    index: Int,
    leg: PassbookCategorySplitDraftLeg,
    currencySymbol: String,
    customCategories: List<PassbookCustomCategory>,
    customCategoriesById: Map<String, PassbookCustomCategory>,
    canRemove: Boolean,
    onRemove: () -> Unit,
) {
    val resolvedCategory = resolvePassbookCategory(leg.categoryKey, customCategoriesById)
    val categoryLabel = resolvedCategory.builtIn?.let { stringResource(it.labelResId) } ?: resolvedCategory.label
    val pickerCd = stringResource(R.string.passbook_detail_split_leg_category_picker_cd, index + 1, categoryLabel)
    val removeCd = stringResource(R.string.passbook_detail_split_leg_remove_cd, index + 1)

    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("detail_split_leg_card_$index"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PrivateSmsFilterChip(
                    selected = leg.isCategoryPickerExpanded,
                    onClick = { leg.isCategoryPickerExpanded = !leg.isCategoryPickerExpanded },
                    label = {
                        Text(
                            text =
                                stringResource(
                                    R.string.passbook_detail_split_leg_category_label,
                                    index + 1,
                                    categoryLabel,
                                ),
                        )
                    },
                    role = Role.Button,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .disclosureState(leg.isCategoryPickerExpanded)
                            .semantics { contentDescription = pickerCd }
                            .testTag("detail_split_leg_category_$index"),
                )
                if (canRemove) {
                    IconButton(
                        onClick = onRemove,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("detail_split_leg_remove_$index"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = removeCd,
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            if (leg.isCategoryPickerExpanded) {
                PrivateSmsSingleSelectChipGroup(
                    layout = SingleSelectChipLayout.FlowWrap,
                    groupModifier = Modifier.testTag("detail_split_leg_picker_$index"),
                    horizontalSpacing = 6.dp,
                    verticalSpacing = 6.dp,
                ) {
                    PassbookExpenseCategory.entries.forEach { builtIn ->
                        val key = PassbookCategoryKey.of(builtIn)
                        RadioChip(
                            selected = leg.categoryKey == key,
                            onClick = {
                                leg.categoryKey = key
                                leg.isCategoryPickerExpanded = false
                            },
                            label = { Text(stringResource(builtIn.labelResId)) },
                            leadingIcon = {
                                PassbookCategoryIconBadge(
                                    iconKey = builtIn.defaultIconKey,
                                    colorToken = builtIn.defaultColorToken,
                                    badgeSize = 18.dp,
                                    iconSize = 12.dp,
                                )
                            },
                            shape = CircleShape,
                            modifier = Modifier.testTag("detail_split_leg_${index}_cat_${builtIn.name}"),
                        )
                    }
                    customCategories.forEach { custom ->
                        RadioChip(
                            selected = leg.categoryKey == custom.key,
                            onClick = {
                                leg.categoryKey = custom.key
                                leg.isCategoryPickerExpanded = false
                            },
                            label = { Text(custom.label) },
                            leadingIcon = {
                                PassbookCategoryIconBadge(
                                    iconKey = custom.effectiveIconKey,
                                    colorToken = custom.effectiveColorToken,
                                    badgeSize = 18.dp,
                                    iconSize = 12.dp,
                                )
                            },
                            shape = CircleShape,
                            modifier = Modifier.testTag("detail_split_leg_${index}_cat_${custom.key.rawKey}"),
                        )
                    }
                }
            }

            PassbookPrivacyAmountField(
                state = leg.amountState,
                label = stringResource(R.string.passbook_detail_split_leg_amount_label, currencySymbol),
                placeholder = stringResource(R.string.passbook_detail_split_leg_amount_placeholder),
                privacyHint = stringResource(R.string.passbook_detail_split_leg_amount_privacy_hint),
                revealContentDescription = stringResource(R.string.passbook_detail_split_leg_amount_reveal_cd),
                hideContentDescription = stringResource(R.string.passbook_detail_split_leg_amount_hide_cd),
                inputTestTag = "detail_split_leg_amount_$index",
                revealButtonTestTag = "detail_split_leg_reveal_$index",
                hintTestTag = "detail_split_leg_privacy_hint_$index",
                modifier = Modifier.fillMaxWidth(),
            )

            PrivateSmsLabeledTextField(
                value = leg.note,
                onValueChange = { leg.note = it },
                label = stringResource(R.string.passbook_detail_split_leg_note_label),
                placeholder = stringResource(R.string.passbook_detail_split_leg_note_placeholder),
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("detail_split_leg_note_$index"),
            )
        }
    }
}
