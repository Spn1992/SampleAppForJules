package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.theme.topOnly
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.intelligence.extractors.IndianFinancialSmsExtractor

@Suppress("LongMethod", "LongParameterList")
internal fun LazyListScope.settledActivityItems(
    combined: List<FinancialTransaction>,
    selectedAccount: FinancialAccountRef?,
    selectedAccountDisplayName: String? = selectedAccount?.displayName,
    hideBalances: Boolean,
    topPadding: Dp,
    searchQuery: String = "",
    directionFilter: PassbookDirectionFilter = PassbookDirectionFilter.ALL,
    selectedCategory: PassbookExpenseCategory? = null,
    selectedCategoryKey: PassbookCategoryKey? = selectedCategory?.let(PassbookCategoryKey::of),
    customCategories: List<PassbookCustomCategory> = emptyList(),
    categoryOverrides: Map<String, PassbookExpenseCategory> = emptyMap(),
    categoryKeyOverrides: Map<String, PassbookCategoryKey> =
        categoryOverrides.mapValues { (_, cat) -> PassbookCategoryKey.of(cat) },
    merchantCategoryRules: Map<String, PassbookCategoryKey> = emptyMap(),
    transactionAnnotations: Map<String, TransactionAnnotation> = emptyMap(),
    hasActiveFilters: Boolean = selectedAccount != null,
    onSearchQueryChange: (String) -> Unit = {},
    onSelectDirectionFilter: (PassbookDirectionFilter) -> Unit = {},
    onToggleCategoryFilter: (PassbookExpenseCategory) -> Unit = {},
    onToggleCategoryKeyFilter: ((PassbookCategoryKey) -> Unit)? = null,
    onClearAccountFilter: () -> Unit,
    onClearAllFilters: () -> Unit = onClearAccountFilter,
    onAddManualCashClick: (() -> Unit)? = null,
    onExportCsvClick: (() -> Unit)? = null,
    onRowClick: (FinancialTransaction) -> Unit,
) {
    item(key = "settled_activity_header") {
        SettledActivityHeaderRow(
            selectedAccountLabel = selectedAccountDisplayName,
            topPadding = topPadding,
            onClearAccountFilter = onClearAccountFilter,
            onAddManualCashClick = onAddManualCashClick,
            onExportCsvClick = onExportCsvClick,
        )
    }

    item(key = "settled_activity_filters") {
        PassbookActivityFiltersBar(
            searchQuery = searchQuery,
            directionFilter = directionFilter,
            selectedCategoryKey = selectedCategoryKey,
            customCategories = customCategories,
            onSearchQueryChange = onSearchQueryChange,
            onSelectDirectionFilter = onSelectDirectionFilter,
            onToggleCategoryKeyFilter = { key ->
                if (onToggleCategoryKeyFilter != null) {
                    onToggleCategoryKeyFilter(key)
                } else {
                    key.builtInOrNull?.let(onToggleCategoryFilter)
                }
            },
        )
    }

    if (combined.isEmpty()) {
        item(key = "settled_activity_empty") {
            SettledActivityEmptyCard(
                selectedAccountLabel = selectedAccountDisplayName,
                hasActiveFilters = hasActiveFilters,
                onClearAllFilters = onClearAllFilters,
            )
        }
    } else {
        val totalCount = combined.size
        itemsIndexed(
            items = combined,
            key = { _, txn -> txn.id },
        ) { index, txn ->
            val explicitKey =
                categoryKeyOverrides[txn.id]
                    ?: merchantCategoryRules[normalizeMerchantRuleKey(txn.merchantNormalized)]
            val customLabel =
                explicitKey?.let { key ->
                    if (key.builtInOrNull == null) {
                        resolvePassbookCategory(key, customCategories).label
                    } else {
                        null
                    }
                }
            val builtInOverride = categoryOverrides[txn.id] ?: explicitKey?.builtInOrNull
            SettledActivityRowSurface(
                txn = txn,
                index = index,
                totalCount = totalCount,
                hideBalances = hideBalances,
                categoryOverride = builtInOverride,
                customCategoryLabel = customLabel,
                annotation = transactionAnnotations[txn.id],
                onClick = { onRowClick(txn) },
            )
        }
    }
}

@Composable
private fun PassbookActivityFiltersBar(
    searchQuery: String,
    directionFilter: PassbookDirectionFilter,
    selectedCategoryKey: PassbookCategoryKey?,
    customCategories: List<PassbookCustomCategory>,
    onSearchQueryChange: (String) -> Unit,
    onSelectDirectionFilter: (PassbookDirectionFilter) -> Unit,
    onToggleCategoryKeyFilter: (PassbookCategoryKey) -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PrivateSmsSearchField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            label = stringResource(R.string.passbook_search_label),
            placeholder = stringResource(R.string.passbook_search_placeholder),
            clearButtonContentDescription = stringResource(R.string.passbook_search_clear_cd),
            clearButtonTestTag = "passbook_search_clear_btn",
            shape = MaterialTheme.shapes.large,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .testTag("passbook_search_input"),
        )

        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .testTag("passbook_filter_chips_row"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PassbookDirectionFilter.entries.forEach { dir ->
                    val isSelected = directionFilter == dir
                    PrivateSmsFilterChip(
                        selected = isSelected,
                        onClick = { onSelectDirectionFilter(dir) },
                        label = { Text(stringResource(dir.labelResId)) },
                        role = Role.RadioButton,
                        modifier = Modifier.testTag("passbook_direction_${dir.name}"),
                    )
                }
            }
            PassbookExpenseCategory.entries.forEach { category ->
                val categoryKey = PassbookCategoryKey.of(category)
                val isSelected = selectedCategoryKey == categoryKey
                PrivateSmsFilterChip(
                    selected = isSelected,
                    onClick = { onToggleCategoryKeyFilter(categoryKey) },
                    label = { Text(stringResource(category.labelResId)) },
                    modifier = Modifier.testTag("passbook_category_${category.name}"),
                )
            }
            customCategories.forEach { custom ->
                val isSelected = selectedCategoryKey == custom.key
                PrivateSmsFilterChip(
                    selected = isSelected,
                    onClick = { onToggleCategoryKeyFilter(custom.key) },
                    label = { Text(custom.label) },
                    modifier = Modifier.testTag("passbook_category_${custom.key.rawKey}"),
                )
            }
        }
    }
}

@Composable
private fun SettledActivityHeaderRow(
    selectedAccountLabel: String?,
    topPadding: Dp,
    onClearAccountFilter: () -> Unit,
    onAddManualCashClick: (() -> Unit)? = null,
    onExportCsvClick: (() -> Unit)? = null,
) {
    FlowRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = topPadding, bottom = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        SectionHeader(
            title = stringResource(R.string.passbook_settled_activity_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (onAddManualCashClick != null) {
                TextButton(
                    onClick = onAddManualCashClick,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookManualCashTestTags.ADD_CASH_BUTTON),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.passbook_add_cash_button),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            }
            if (onExportCsvClick != null) {
                TextButton(
                    onClick = onExportCsvClick,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("passbook_export_csv_btn"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Download,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.passbook_export_csv_button),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            }
            if (selectedAccountLabel != null) {
                val clearFilterCd = stringResource(R.string.passbook_clear_account_filter_cd, selectedAccountLabel)
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .clickable(onClick = onClearAccountFilter)
                            .semantics(mergeDescendants = true) {
                                role = Role.Button
                                contentDescription = clearFilterCd
                            }.testTag("clear_account_filter_chip"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = selectedAccountLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettledActivityEmptyCard(
    selectedAccountLabel: String?,
    hasActiveFilters: Boolean,
    onClearAllFilters: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .testTag("settled_activity_empty_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text =
                    when {
                        hasActiveFilters -> stringResource(R.string.passbook_empty_filters)
                        selectedAccountLabel != null -> stringResource(R.string.passbook_empty_account, selectedAccountLabel)
                        else -> stringResource(R.string.passbook_empty_default)
                    },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (hasActiveFilters) {
                OutlinedButton(
                    onClick = onClearAllFilters,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("passbook_clear_filters_button"),
                ) {
                    Text(stringResource(R.string.passbook_clear_filters))
                }
            }
        }
    }
}

@Composable
private fun SettledActivityRowSurface(
    txn: FinancialTransaction,
    index: Int,
    totalCount: Int,
    hideBalances: Boolean,
    categoryOverride: PassbookExpenseCategory? = null,
    customCategoryLabel: String? = null,
    annotation: TransactionAnnotation? = null,
    onClick: () -> Unit,
) {
    val isFirst = index == 0
    val isLast = index == totalCount - 1
    val rowShape =
        when {
            isFirst && isLast -> MaterialTheme.shapes.medium
            isFirst -> MaterialTheme.shapes.medium.topOnly()
            isLast -> MaterialTheme.shapes.medium.copy(topStart = ZeroCornerSize, topEnd = ZeroCornerSize)
            else -> RectangleShape
        }
    val borderColor = MaterialTheme.colorScheme.outline
    Surface(
        shape = rowShape,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = if (isFirst && isLast) BorderStroke(1.dp, borderColor) else null,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .then(
                    if (isFirst && isLast) {
                        Modifier
                    } else {
                        Modifier
                            .clip(rowShape)
                            .settledActivitySegmentBorder(
                                isFirst = isFirst,
                                isLast = isLast,
                                borderColor = borderColor,
                            )
                    },
                ),
    ) {
        Column {
            if (index > 0) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outline,
                    thickness = 1.dp,
                )
            }
            ActivityTransactionRow(
                txn = txn,
                hideBalances = hideBalances,
                categoryOverride = categoryOverride,
                customCategoryLabel = customCategoryLabel,
                annotation = annotation,
                onClick = onClick,
            )
        }
    }
}

private fun Modifier.settledActivitySegmentBorder(
    isFirst: Boolean,
    isLast: Boolean,
    borderColor: Color,
): Modifier =
    drawWithContent {
        drawContent()
        val strokePx = 1.dp.toPx()
        val half = strokePx / 2f
        val radiusPx = 12.dp.toPx() - half
        val width = size.width
        val height = size.height
        val stroke = Stroke(width = strokePx)
        when {
            isFirst -> drawPath(topSegmentBorderPath(width, height, half, radiusPx), color = borderColor, style = stroke)
            isLast -> drawPath(bottomSegmentBorderPath(width, height, half, radiusPx), color = borderColor, style = stroke)
            else -> {
                drawLine(borderColor, Offset(half, 0f), Offset(half, height), strokeWidth = strokePx)
                drawLine(borderColor, Offset(width - half, 0f), Offset(width - half, height), strokeWidth = strokePx)
            }
        }
    }

private fun topSegmentBorderPath(
    width: Float,
    height: Float,
    half: Float,
    radiusPx: Float,
): Path =
    Path().apply {
        moveTo(half, height)
        lineTo(half, half + radiusPx)
        arcTo(
            rect = Rect(half, half, half + 2f * radiusPx, half + 2f * radiusPx),
            startAngleDegrees = 180f,
            sweepAngleDegrees = 90f,
            forceMoveTo = false,
        )
        lineTo(width - half - radiusPx, half)
        arcTo(
            rect = Rect(width - half - 2f * radiusPx, half, width - half, half + 2f * radiusPx),
            startAngleDegrees = 270f,
            sweepAngleDegrees = 90f,
            forceMoveTo = false,
        )
        lineTo(width - half, height)
    }

private fun bottomSegmentBorderPath(
    width: Float,
    height: Float,
    half: Float,
    radiusPx: Float,
): Path =
    Path().apply {
        moveTo(half, 0f)
        lineTo(half, height - half - radiusPx)
        arcTo(
            rect = Rect(half, height - half - 2f * radiusPx, half + 2f * radiusPx, height - half),
            startAngleDegrees = 180f,
            sweepAngleDegrees = -90f,
            forceMoveTo = false,
        )
        lineTo(width - half - radiusPx, height - half)
        arcTo(
            rect =
                Rect(
                    width - half - 2f * radiusPx,
                    height - half - 2f * radiusPx,
                    width - half,
                    height - half,
                ),
            startAngleDegrees = 90f,
            sweepAngleDegrees = -90f,
            forceMoveTo = false,
        )
        lineTo(width - half, 0f)
    }

@Composable
internal fun formatActivityTransactionSubtitle(
    txn: FinancialTransaction,
    hideBalances: Boolean,
): String {
    if (isManualCashTransaction(txn)) {
        return stringResource(
            R.string.passbook_subtitle_manual_cash,
            PassbookDateFormatters.formatDayMonth(txn.occurredAtEpochMillis),
        )
    }
    val shortInst =
        txn.institution
            .replace(" Bank", "")
            .replace(" Credit Card", "")
            .replace(" Card", "")

    return when (txn.state) {
        FinancialTransactionState.INTERNAL_TRANSFER -> {
            if (txn.counterpartyLast4 != null) {
                stringResource(
                    R.string.passbook_subtitle_transfer_to,
                    shortInst,
                    txn.last4,
                    txn.counterpartyLast4!!,
                )
            } else {
                stringResource(
                    R.string.passbook_subtitle_excluded_from_spend,
                    shortInst,
                    txn.last4,
                )
            }
        }
        FinancialTransactionState.MANDATE_REGISTRATION -> {
            stringResource(
                R.string.passbook_subtitle_mandate_cap,
                shortInst,
                txn.last4,
                InrCurrencyFormatter.formatMaskedOrValue(
                    txn.maxMandateCapPaise ?: txn.amountPaise,
                    hideBalances,
                ),
            )
        }
        FinancialTransactionState.CREDIT_CARD_UPI_SPEND -> {
            if (txn.last4 == IndianFinancialSmsExtractor.UNKNOWN_LAST4) shortInst else "$shortInst ··${txn.last4}"
        }
        else -> {
            val instLabel =
                if (txn.last4 == IndianFinancialSmsExtractor.UNKNOWN_LAST4) shortInst else "$shortInst ··${txn.last4}"
            if (txn.rrn != null && !txn.isAutoPayMatched) {
                if (txn.last4 == IndianFinancialSmsExtractor.UNKNOWN_LAST4) {
                    stringResource(
                        R.string.passbook_subtitle_upi_ref_unknown_last4,
                        instLabel,
                        txn.rrn!!,
                    )
                } else {
                    stringResource(
                        R.string.passbook_subtitle_upi_ref,
                        shortInst,
                        txn.last4,
                        txn.rrn!!,
                    )
                }
            } else {
                instLabel
            }
        }
    }
}
