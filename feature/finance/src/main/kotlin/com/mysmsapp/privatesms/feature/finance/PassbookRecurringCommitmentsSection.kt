package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleActionRowLayout
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.accessibleLabelWithContext
import com.mysmsapp.privatesms.core.designsystem.component.disclosureState
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import kotlin.math.abs

object PassbookRecurringCommitmentsTestTags {
    const val FILTER_GROUP = "passbook_recurring_filter_group"
    const val FILTER_EMPTY_STATE = "passbook_recurring_filter_empty"
    const val FILTER_SHOW_ALL_BUTTON = "passbook_recurring_filter_show_all"
    const val RENEWAL_ALERTS_SETTINGS_BUTTON = "passbook_recurring_renewal_alerts_settings_button"
    const val RENEWAL_ALERTS_SETTINGS_DIALOG = "passbook_recurring_renewal_alerts_settings_dialog"
    const val RENEWAL_ALERTS_GLOBAL_TOGGLE = "passbook_recurring_renewal_alerts_global_toggle"
    const val RENEWAL_ALERTS_PERMISSION_BANNER = "passbook_recurring_renewal_alerts_permission_banner"
    const val RENEWAL_ALERTS_OPEN_SETTINGS_BUTTON = "passbook_recurring_renewal_alerts_open_settings_button"
    const val RENEWAL_ALERTS_DONE_BUTTON = "passbook_recurring_renewal_alerts_done_button"

    fun renewalAlertsDefaultLeadChip(days: Int): String = "passbook_recurring_renewal_alerts_default_lead_$days"

    fun recurringGroupHeader(kind: PassbookCommitmentKind): String = "passbook_recurring_group_${kind.name}"

    fun recurringGroupFilterChip(kind: PassbookCommitmentKind?): String = "passbook_recurring_filter_${kind?.name ?: "ALL"}"

    fun recurringBillManageButton(merchantKey: String): String = "passbook_recurring_manage_$merchantKey"

    fun recurringBillPriceChangeBadge(merchantKey: String): String = "passbook_recurring_price_change_$merchantKey"

    fun recurringBillEmiBadge(merchantKey: String): String = "passbook_recurring_emi_remaining_$merchantKey"
}

@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
@Composable
internal fun PassbookRecurringBillsCard(
    summary: PassbookRecurringBillsSummary,
    hideBalances: Boolean,
    modifier: Modifier = Modifier,
    selectedRecurringMerchantKey: String? = null,
    onSelectRecurringBill: ((PassbookRecurringBillItem) -> Unit)? = null,
    onManageRecurringCommitment: ((PassbookRecurringBillItem) -> Unit)? = null,
    onAddManualRecurring: (() -> Unit)? = null,
    manualIncomeTemplates: List<ManualRecurringTemplate> = emptyList(),
    onManageManualTemplate: ((ManualRecurringTemplate) -> Unit)? = null,
    initiallyExpanded: Boolean = false,
    recurringRenewalAlertsEnabled: Boolean = true,
    recurringRenewalDefaultLeadDays: Int = PassbookRecurringRenewalAlertKeys.DEFAULT_REMINDER_LEAD_DAYS,
    onSetRecurringRenewalAlertsEnabled: ((Boolean) -> Unit)? = null,
    onSetRecurringRenewalDefaultLeadDays: ((Int) -> Unit)? = null,
    onRequestNotificationPermission: (((Boolean) -> Unit) -> Unit)? = null,
) {
    var selectedKindFilter by remember { mutableStateOf<PassbookCommitmentKind?>(null) }
    var isExpanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    var showRenewalAlertsSettingsDialog by rememberSaveable { mutableStateOf(false) }
    val localRenewalCallbacks = LocalPassbookRecurringRenewalCallbacks.current
    val effectiveOnSetAlertsEnabled =
        onSetRecurringRenewalAlertsEnabled ?: localRenewalCallbacks?.onSetRecurringRenewalAlertsEnabled
    val effectiveOnSetDefaultLeadDays =
        onSetRecurringRenewalDefaultLeadDays ?: localRenewalCallbacks?.onSetRecurringRenewalDefaultLeadDays

    val allGroups =
        remember(summary) {
            summary.groupedSections.ifEmpty { PassbookRecurringCommitmentsEngine.groupItems(summary.items) }
        }
    val availableKinds = remember(allGroups) { allGroups.map { it.kind } }
    LaunchedEffect(availableKinds, selectedKindFilter) {
        if (selectedKindFilter !in availableKinds) selectedKindFilter = null
    }
    val effectiveKindFilter = selectedKindFilter?.takeIf { it in availableKinds }
    val filteredItems =
        remember(summary.items, effectiveKindFilter) {
            if (effectiveKindFilter == null) {
                summary.items
            } else {
                summary.items.filter { it.commitmentKind == effectiveKindFilter }
            }
        }
    val previewLimit = PassbookRecurringBillsSummary.DEFAULT_MAX_RECURRING_ITEMS
    val canExpand = filteredItems.size > previewLimit
    val visibleItems = filteredItems.take(if (isExpanded) filteredItems.size else previewLimit)
    val visibleGroups =
        remember(visibleItems) {
            PassbookRecurringCommitmentsEngine.groupItems(visibleItems)
        }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookAnalyticsTestTags.RECURRING_BILLS_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val hasAlertsAction =
                effectiveOnSetAlertsEnabled != null || effectiveOnSetDefaultLeadDays != null
            val hasHeaderActions = hasAlertsAction || onAddManualRecurring != null
            AdaptiveHeaderRow(
                titleContent = { titleModifier ->
                    SectionHeader(
                        title = stringResource(R.string.passbook_insights_recurring_title),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = titleModifier,
                    )
                },
                trailingContent = {
                    if (hasHeaderActions) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (hasAlertsAction) {
                                val alertsLabel = stringResource(R.string.passbook_recurring_alerts_action)
                                val alertsCd = stringResource(R.string.passbook_recurring_alerts_action_cd)
                                TextButton(
                                    onClick = { showRenewalAlertsSettingsDialog = true },
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag(PassbookRecurringCommitmentsTestTags.RENEWAL_ALERTS_SETTINGS_BUTTON)
                                            .accessibleLabelWithContext(
                                                visibleLabel = alertsLabel,
                                                supplementalContext = alertsCd,
                                            ),
                                ) {
                                    Text(
                                        text = alertsLabel,
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }
                            }
                            if (onAddManualRecurring != null) {
                                val addLabel = stringResource(R.string.passbook_manual_recurring_add_action)
                                val addCd = stringResource(R.string.passbook_manual_recurring_add_cd)
                                TextButton(
                                    onClick = onAddManualRecurring,
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag(PassbookManualRecurringTestTags.ADD_BUTTON)
                                            .accessibleLabelWithContext(
                                                visibleLabel = addLabel,
                                                supplementalContext = addCd,
                                            ),
                                ) {
                                    Text(
                                        text = addLabel,
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }
                            }
                        }
                    }
                },
            )
            if (summary.isEmpty && manualIncomeTemplates.isEmpty()) {
                Text(
                    text = stringResource(R.string.passbook_insights_recurring_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(PassbookAnalyticsTestTags.RECURRING_BILLS_EMPTY),
                )
            } else {
                if (!summary.isEmpty) {
                    RecurringOutflowHeader(summary = summary, hideBalances = hideBalances)
                    if (allGroups.size > 1) {
                        RecurringGroupFilterRow(
                            groups = allGroups,
                            selectedKind = effectiveKindFilter,
                            onSelectKind = { selectedKindFilter = it },
                        )
                    }
                    if (filteredItems.isEmpty()) {
                        RecurringFilterEmptyState(
                            onShowAll = { selectedKindFilter = null },
                        )
                    } else {
                        RecurringGroupedList(
                            groups = visibleGroups,
                            hideBalances = hideBalances,
                            selectedRecurringMerchantKey = selectedRecurringMerchantKey,
                            onSelectRecurringBill = onSelectRecurringBill,
                            onManageRecurringCommitment = onManageRecurringCommitment,
                        )
                    }
                    if (canExpand) {
                        TextButton(
                            onClick = { isExpanded = !isExpanded },
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .disclosureState(isExpanded)
                                    .testTag(PassbookAnalyticsTestTags.RECURRING_BILLS_EXPAND_TOGGLE),
                        ) {
                            Text(
                                text =
                                    if (isExpanded) {
                                        stringResource(R.string.passbook_recurring_collapse)
                                    } else {
                                        stringResource(R.string.passbook_recurring_expand_all, filteredItems.size)
                                    },
                            )
                        }
                    }
                }
                if (manualIncomeTemplates.isNotEmpty()) {
                    if (!summary.isEmpty) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    RecurringManualIncomeSection(
                        incomeTemplates = manualIncomeTemplates,
                        hideBalances = hideBalances,
                        onManageTemplate = onManageManualTemplate,
                    )
                }
            }
        }
    }

    if (showRenewalAlertsSettingsDialog) {
        PassbookRecurringRenewalAlertSettingsDialog(
            alertsEnabled = recurringRenewalAlertsEnabled,
            defaultLeadDays = recurringRenewalDefaultLeadDays,
            onSetAlertsEnabled = { enabled -> effectiveOnSetAlertsEnabled?.invoke(enabled) },
            onSetDefaultLeadDays = { leadDays -> effectiveOnSetDefaultLeadDays?.invoke(leadDays) },
            onRequestNotificationPermission = onRequestNotificationPermission,
            onDismiss = { showRenewalAlertsSettingsDialog = false },
        )
    }
}

@Composable
private fun RecurringOutflowHeader(
    summary: PassbookRecurringBillsSummary,
    hideBalances: Boolean,
) {
    val monthlyDisplay = passbookMaskedAmountDisplay(summary.totalMonthlyPaise, hideBalances)
    val annualDisplay = passbookMaskedAmountDisplay(summary.totalAnnualizedPaise, hideBalances)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            PassbookMaskedText(
                visualText =
                    stringResource(
                        R.string.passbook_insights_recurring_total_summary,
                        monthlyDisplay.visualText,
                        summary.activeCount,
                    ),
                spokenText =
                    stringResource(
                        R.string.passbook_insights_recurring_total_summary,
                        monthlyDisplay.spokenText,
                        summary.activeCount,
                    ),
                isMasked = hideBalances,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag(PassbookAnalyticsTestTags.RECURRING_BILLS_TOTAL),
            )
            PassbookMaskedText(
                visualText = stringResource(R.string.passbook_insights_recurring_annual_summary, annualDisplay.visualText),
                spokenText = stringResource(R.string.passbook_insights_recurring_annual_summary, annualDisplay.spokenText),
                isMasked = hideBalances,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(PassbookAnalyticsTestTags.RECURRING_BILLS_ANNUAL_TOTAL),
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text =
                    stringResource(
                        R.string.passbook_insights_recurring_counts_breakdown,
                        summary.upcomingCount,
                        summary.paidCount,
                    ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (summary.pausedCount > 0 || summary.cancelledCount > 0) {
                Text(
                    text =
                        stringResource(
                            R.string.passbook_insights_recurring_inactive_breakdown,
                            summary.pausedCount,
                            summary.cancelledCount,
                        ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun RecurringGroupFilterRow(
    groups: List<PassbookRecurringCommitmentGroup>,
    selectedKind: PassbookCommitmentKind?,
    onSelectKind: (PassbookCommitmentKind?) -> Unit,
) {
    PrivateSmsSingleSelectChipGroup(
        layout = SingleSelectChipLayout.FlowWrap,
        groupModifier = Modifier.testTag(PassbookRecurringCommitmentsTestTags.FILTER_GROUP),
        horizontalSpacing = 6.dp,
        verticalSpacing = 6.dp,
    ) {
        val allLabel = stringResource(R.string.passbook_recurring_group_all)
        RadioChip(
            selected = selectedKind == null,
            onClick = { onSelectKind(null) },
            label = { Text(text = allLabel) },
            modifier = Modifier.testTag(PassbookRecurringCommitmentsTestTags.recurringGroupFilterChip(null)),
        )
        groups.forEach { group ->
            val groupLabel = "${stringResource(group.kind.labelResId)} (${group.items.size})"
            RadioChip(
                selected = selectedKind == group.kind,
                onClick = { onSelectKind(if (selectedKind == group.kind) null else group.kind) },
                label = { Text(text = groupLabel) },
                modifier = Modifier.testTag(PassbookRecurringCommitmentsTestTags.recurringGroupFilterChip(group.kind)),
            )
        }
    }
}

@Composable
private fun RecurringFilterEmptyState(
    onShowAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookRecurringCommitmentsTestTags.FILTER_EMPTY_STATE),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        AccessibleInlineStatusText(
            text = stringResource(R.string.passbook_recurring_filter_empty),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(
            onClick = onShowAll,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(PassbookRecurringCommitmentsTestTags.FILTER_SHOW_ALL_BUTTON),
        ) {
            Text(text = stringResource(R.string.passbook_recurring_filter_show_all))
        }
    }
}

@Composable
private fun RecurringGroupedList(
    groups: List<PassbookRecurringCommitmentGroup>,
    hideBalances: Boolean,
    selectedRecurringMerchantKey: String?,
    onSelectRecurringBill: ((PassbookRecurringBillItem) -> Unit)?,
    onManageRecurringCommitment: ((PassbookRecurringBillItem) -> Unit)?,
) {
    var runningIndex = 0
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        groups.forEachIndexed { groupIdx, group ->
            if (groupIdx > 0) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            val groupMonthlyDisplay = passbookMaskedAmountDisplay(group.activeMonthlyPaise, hideBalances)
            val groupKindLabel = stringResource(group.kind.labelResId)
            val visualHeaderText =
                stringResource(
                    R.string.passbook_recurring_group_header,
                    groupKindLabel,
                    group.items.size,
                    groupMonthlyDisplay.visualText,
                )
            val spokenHeaderText =
                stringResource(
                    R.string.passbook_recurring_group_header,
                    groupKindLabel,
                    group.items.size,
                    groupMonthlyDisplay.spokenText,
                )
            SectionHeader(
                title = visualHeaderText,
                contentDescription = if (hideBalances) spokenHeaderText else null,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(PassbookRecurringCommitmentsTestTags.recurringGroupHeader(group.kind)),
            )
            group.items.forEach { item ->
                val rowIndex = runningIndex++
                RecurringCommitmentRow(
                    index = rowIndex,
                    item = item,
                    hideBalances = hideBalances,
                    isSelected = selectedRecurringMerchantKey == item.merchantKey,
                    onClick = onSelectRecurringBill?.let { callback -> { callback(item) } },
                    onManage = onManageRecurringCommitment?.let { callback -> { callback(item) } },
                )
            }
        }
    }
}

private data class RecurringCommitmentBadgeLabels(
    val statusLabel: String,
    val cadenceLabel: String,
    val manualBadgeLabel: String?,
    val priceChangeLabel: String?,
    val remainingEmiLabel: String?,
) {
    val spokenSummary: String
        get() =
            buildList {
                add(statusLabel)
                add(cadenceLabel)
                if (manualBadgeLabel != null) add(manualBadgeLabel)
                if (priceChangeLabel != null) add(priceChangeLabel)
                if (remainingEmiLabel != null) add(remainingEmiLabel)
            }.joinToString(", ")
}

@Composable
private fun resolveCommitmentBadgeLabels(
    item: PassbookRecurringBillItem,
    hideBalances: Boolean,
): RecurringCommitmentBadgeLabels {
    val statusLabel = resolveStatusBadgeText(item)
    val cadenceLabel = stringResource(item.cadence.labelResId)
    val manualBadgeLabel =
        if (item.manualTemplateId != null) {
            stringResource(R.string.passbook_manual_recurring_badge)
        } else {
            null
        }
    val priceChangeLabel =
        item.priceChange?.let { change ->
            if (hideBalances) {
                if (change.isIncrease) {
                    stringResource(R.string.passbook_recurring_price_up_masked)
                } else {
                    stringResource(R.string.passbook_recurring_price_down_masked)
                }
            } else {
                val formattedDelta = InrCurrencyFormatter.formatAmount(abs(change.deltaPaise))
                val pct = abs(change.deltaPercent)
                if (change.isIncrease) {
                    stringResource(R.string.passbook_recurring_price_up, formattedDelta, pct)
                } else {
                    stringResource(R.string.passbook_recurring_price_down, formattedDelta, pct)
                }
            }
        }
    val remainingEmiLabel =
        item.remainingInstallments?.let { remaining ->
            if (remaining <= 0) {
                stringResource(R.string.passbook_recurring_emi_completed)
            } else {
                pluralStringResource(R.plurals.passbook_recurring_emi_remaining, remaining, remaining)
            }
        }
    return RecurringCommitmentBadgeLabels(
        statusLabel = statusLabel,
        cadenceLabel = cadenceLabel,
        manualBadgeLabel = manualBadgeLabel,
        priceChangeLabel = priceChangeLabel,
        remainingEmiLabel = remainingEmiLabel,
    )
}

@Composable
private fun RecurringCommitmentRow(
    index: Int,
    item: PassbookRecurringBillItem,
    hideBalances: Boolean,
    isSelected: Boolean,
    onClick: (() -> Unit)?,
    onManage: (() -> Unit)?,
) {
    val amountDisplay = passbookMaskedAmountDisplay(item.amountPaise, hideBalances)
    val badgeLabels = resolveCommitmentBadgeLabels(item = item, hideBalances = hideBalances)
    val detailText = buildCommitmentDetailText(item)
    val merchantName =
        item.merchantDisplayName.ifBlank {
            stringResource(R.string.passbook_unknown_merchant)
        }
    val rowCd =
        stringResource(
            R.string.passbook_insights_recurring_row_cd,
            merchantName,
            amountDisplay.spokenText,
            badgeLabels.spokenSummary,
            detailText,
        )
    val rowContainerColor =
        if (isSelected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
    val outerModifier =
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(rowContainerColor)
            .padding(horizontal = if (isSelected) 8.dp else 4.dp, vertical = 6.dp)
    AccessibleActionRowLayout(
        modifier = outerModifier,
        horizontalSpacing = 8.dp,
        footer =
            onManage?.let { manageAction ->
                {
                    val manageCd = stringResource(R.string.passbook_recurring_manage_cd, merchantName)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(
                            onClick = manageAction,
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(PassbookRecurringCommitmentsTestTags.recurringBillManageButton(item.merchantKey))
                                    .semantics { contentDescription = manageCd },
                        ) {
                            Text(
                                text = stringResource(R.string.passbook_recurring_manage_action),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            },
    ) { primaryModifier ->
        Column(
            modifier =
                primaryModifier
                    .heightIn(min = 48.dp)
                    .testTag(PassbookAnalyticsTestTags.recurringBillRow(index))
                    .then(
                        if (onClick != null) {
                            Modifier.clickable(role = Role.Button, onClick = onClick)
                        } else {
                            Modifier
                        },
                    ).passbookMaskedContainerSemantics(
                        contentDescription = rowCd,
                        role = if (onClick != null) Role.Button else null,
                        selected = isSelected,
                    ),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = merchantName,
                    style =
                        MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                    color =
                        if (isSelected) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                PassbookMaskedText(
                    visualText = amountDisplay.visualText,
                    spokenText = amountDisplay.spokenText,
                    isMasked = hideBalances,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color =
                        if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                )
            }
            RecurringCommitmentBadgesRow(
                item = item,
                badgeLabels = badgeLabels,
            )
            Text(
                text = detailText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun RecurringCommitmentBadgesRow(
    item: PassbookRecurringBillItem,
    badgeLabels: RecurringCommitmentBadgeLabels,
) {
    val isInactive = item.lifecycleState != PassbookCommitmentLifecycleState.ACTIVE
    val isUpcoming = item.status == PassbookRecurringBillStatus.UPCOMING && !isInactive
    val statusBg =
        when {
            isInactive -> MaterialTheme.colorScheme.surfaceVariant
            isUpcoming -> MaterialTheme.colorScheme.tertiaryContainer
            else -> MaterialTheme.colorScheme.secondaryContainer
        }
    val statusFg =
        when {
            isInactive -> MaterialTheme.colorScheme.onSurfaceVariant
            isUpcoming -> MaterialTheme.colorScheme.onTertiaryContainer
            else -> MaterialTheme.colorScheme.onSecondaryContainer
        }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        StateBadgePill(
            text = badgeLabels.statusLabel,
            backgroundColor = statusBg,
            textColor = statusFg,
        )
        StateBadgePill(
            text = badgeLabels.cadenceLabel,
            backgroundColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            textColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (badgeLabels.manualBadgeLabel != null) {
            StateBadgePill(
                text = badgeLabels.manualBadgeLabel,
                backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
                textColor = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
        val priceChange = item.priceChange
        if (priceChange != null && badgeLabels.priceChangeLabel != null) {
            StateBadgePill(
                text = badgeLabels.priceChangeLabel,
                backgroundColor =
                    if (priceChange.isIncrease) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                textColor =
                    if (priceChange.isIncrease) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    },
                modifier =
                    Modifier
                        .semantics(mergeDescendants = true) {}
                        .testTag(PassbookRecurringCommitmentsTestTags.recurringBillPriceChangeBadge(item.merchantKey)),
            )
        }
        if (badgeLabels.remainingEmiLabel != null) {
            StateBadgePill(
                text = badgeLabels.remainingEmiLabel,
                backgroundColor = MaterialTheme.colorScheme.primaryContainer,
                textColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier =
                    Modifier
                        .semantics(mergeDescendants = true) {}
                        .testTag(PassbookRecurringCommitmentsTestTags.recurringBillEmiBadge(item.merchantKey)),
            )
        }
    }
}

@Composable
private fun resolveStatusBadgeText(item: PassbookRecurringBillItem): String =
    when (item.lifecycleState) {
        PassbookCommitmentLifecycleState.PAUSED -> stringResource(R.string.passbook_recurring_lifecycle_paused)
        PassbookCommitmentLifecycleState.CANCELLED -> stringResource(R.string.passbook_recurring_lifecycle_cancelled)
        PassbookCommitmentLifecycleState.ACTIVE ->
            stringResource(
                if (item.status == PassbookRecurringBillStatus.UPCOMING) {
                    R.string.passbook_insights_recurring_status_upcoming
                } else {
                    R.string.passbook_insights_recurring_status_paid
                },
            )
    }

@Composable
private fun buildCommitmentDetailText(item: PassbookRecurringBillItem): String {
    val dateLabel = PassbookDateFormatters.formatDayMonth(item.dateEpochMillis)
    val categoryLabel = item.categoryKey.builtInOrNull?.let { stringResource(it.labelResId) } ?: item.categoryLabel
    val projectedMillis = item.projectedNextDebitEpochMillis
    return when {
        item.lifecycleState != PassbookCommitmentLifecycleState.ACTIVE ->
            stringResource(R.string.passbook_insights_recurring_paid_detail, dateLabel, categoryLabel)
        item.status == PassbookRecurringBillStatus.UPCOMING ->
            stringResource(R.string.passbook_insights_recurring_due_detail, dateLabel, item.accountLast4)
        projectedMillis != null ->
            stringResource(
                R.string.passbook_insights_recurring_next_detail,
                PassbookDateFormatters.formatDayMonth(projectedMillis),
                categoryLabel,
            )
        else ->
            stringResource(R.string.passbook_insights_recurring_paid_detail, dateLabel, categoryLabel)
    }
}
