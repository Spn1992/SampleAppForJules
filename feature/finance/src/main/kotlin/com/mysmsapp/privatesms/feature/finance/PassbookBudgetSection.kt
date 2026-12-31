@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.NotificationPermissionBlockedBanner
import com.mysmsapp.privatesms.core.designsystem.component.PoliteStatusAnnouncement
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsActionChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsToggleRow
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.rememberNotificationPermissionGuard
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

object PassbookBudgetTestTags {
    const val BUDGET_ACTION_BUTTON = "passbook_budget_action_button"
    const val OVERALL_BUDGET_PROGRESS = "passbook_overall_budget_progress"
    const val OVERALL_BUDGET_ROLLOVER_BREAKDOWN = "passbook_overall_budget_rollover_breakdown"
    const val OVERALL_BUDGET_PACE_MARKER = "passbook_overall_budget_pace_marker"
    const val OVERALL_BUDGET_PACE_LINE = "passbook_overall_budget_pace_line"
    const val HERO_BUDGET_SCOPE_NOTE = "passbook_hero_budget_scope_note"
    const val MONTHLY_BUDGET_SUMMARY_CARD = "passbook_monthly_budget_summary_card"
    const val MONTHLY_BUDGET_SCOPE_NOTE = "passbook_monthly_budget_scope_note"
    const val MONTHLY_BUDGET_EMPTY_PROMPT = "passbook_monthly_budget_empty_prompt"
    const val LEFT_TO_BUDGET_STRIP = "passbook_budget_left_to_budget_strip"
    const val LEFT_TO_BUDGET_NO_INCOME = "passbook_budget_left_to_budget_no_income"
    const val LEFT_TO_BUDGET_OVER_ALLOCATED_BADGE = "passbook_budget_left_to_budget_over_allocated_badge"
    const val NON_MONTHLY_BUDGET_SCOPE_NOTICE = "passbook_non_monthly_budget_scope_notice"
    const val SWITCH_TO_MONTH_BUTTON = "passbook_switch_to_month_button"
    const val CATEGORY_BUDGETS_CARD = "passbook_category_budgets_card"
    const val CATEGORY_BUDGETS_SCOPE_NOTE = "passbook_category_budgets_scope_note"
    const val MERCHANT_BUDGETS_CARD = "passbook_merchant_budgets_card"
    const val MERCHANT_BUDGETS_SCOPE_NOTE = "passbook_merchant_budgets_scope_note"
    const val BUDGET_EDITOR_DIALOG = "passbook_budget_editor_dialog"
    const val BUDGET_EDITOR_SCOPE_NOTICE = "passbook_budget_editor_scope_notice"
    const val BUDGET_EDITOR_CLEAR_FILTER_BUTTON = "passbook_budget_editor_clear_filter_button"
    const val BUDGET_MERCHANT_SEARCH_INPUT = "passbook_budget_merchant_search_input"
    const val BUDGET_MERCHANT_CUSTOM_INPUT = "passbook_budget_merchant_custom_input"
    const val BUDGET_MERCHANT_ERROR = "passbook_budget_merchant_error"
    const val BUDGET_AMOUNT_INPUT = "passbook_budget_amount_input"
    const val BUDGET_AMOUNT_ERROR = "passbook_budget_amount_error"
    const val BUDGET_AMOUNT_REVEAL_BUTTON = "passbook_budget_amount_reveal_button"
    const val BUDGET_AMOUNT_PRIVACY_HINT = "passbook_budget_amount_privacy_hint"
    const val BUDGET_AUTOFILL_ROW = "passbook_budget_autofill_row"
    const val BUDGET_AUTOFILL_LAST_MONTH_CHIP = "passbook_budget_autofill_last_month_chip"
    const val BUDGET_AUTOFILL_THREE_MONTH_AVG_CHIP = "passbook_budget_autofill_three_month_avg_chip"
    const val BUDGET_AUTOFILL_STATUS_ANNOUNCEMENT = "passbook_budget_autofill_status_announcement"
    const val BUDGET_MONTH_ONLY_CHECKBOX = "passbook_budget_month_only_checkbox"
    const val BUDGET_ROLLOVER_PREVIEW = "passbook_budget_rollover_preview"
    const val BUDGET_ALERT_NOTIFICATIONS_TOGGLE = "passbook_budget_alert_notifications_toggle"
    const val BUDGET_ALERT_PERMISSION_BANNER = "passbook_budget_alert_permission_banner"
    const val BUDGET_ALERT_OPEN_SETTINGS_BUTTON = "passbook_budget_alert_open_settings_button"
    const val BUDGET_SAVE_BUTTON = "passbook_budget_save_button"
    const val BUDGET_CANCEL_BUTTON = "passbook_budget_cancel_button"
    const val BUDGET_CLEAR_BUTTON = "passbook_budget_clear_button"
    const val BUDGET_CLEAR_CONFIRM_DIALOG = "passbook_budget_clear_confirm_dialog"
    const val BUDGET_CLEAR_CONFIRM_BUTTON = "passbook_budget_clear_confirm_button"
    const val BUDGET_CLEAR_DISMISS_BUTTON = "passbook_budget_clear_dismiss_button"

    fun alertBanner(scopeKey: String): String = "passbook_budget_alert_$scopeKey"

    fun alertStatus(scopeKey: String): String = "passbook_budget_alert_status_$scopeKey"

    fun alertScopeNote(scopeKey: String): String = "passbook_budget_alert_scope_note_$scopeKey"

    fun alertDismiss(scopeKey: String): String = "passbook_budget_alert_dismiss_$scopeKey"

    fun categoryRow(category: PassbookExpenseCategory): String = "passbook_budget_category_${category.name}"

    fun categoryRowByKey(categoryKey: PassbookCategoryKey): String = "passbook_budget_category_${categoryKey.rawKey}"

    fun paceMarker(scopeKey: String): String = "passbook_budget_pace_marker_$scopeKey"

    fun paceLine(scopeKey: String): String = "passbook_budget_pace_line_$scopeKey"

    fun scopeChip(category: PassbookExpenseCategory?): String =
        if (category == null) "passbook_budget_scope_OVERALL" else "passbook_budget_scope_${category.name}"

    fun scopeChipByKey(categoryKey: PassbookCategoryKey?): String =
        if (categoryKey == null) "passbook_budget_scope_OVERALL" else "passbook_budget_scope_${categoryKey.rawKey}"

    fun rolloverPolicyChip(policy: BudgetRolloverPolicy): String = "passbook_budget_rollover_${policy.name}"

    fun warningThresholdChip(percent: Int): String = "passbook_budget_warning_threshold_$percent"

    fun categoryRolloverBreakdown(scopeKey: String): String = "passbook_budget_category_rollover_$scopeKey"

    fun merchantRow(merchantKey: String): String =
        "passbook_budget_merchant_${PassbookMonthlyBudgetEntity.normalizeMerchantKey(merchantKey)}"

    fun merchantRolloverBreakdown(scopeKey: String): String = "passbook_budget_merchant_rollover_$scopeKey"

    fun scopeTypeChip(type: PassbookBudgetScopeType): String = "passbook_budget_scope_type_${type.name}"

    fun merchantOptionChip(merchantKey: String): String =
        "passbook_budget_merchant_option_${PassbookMonthlyBudgetEntity.normalizeMerchantKey(merchantKey)}"
}

enum class PassbookBudgetScopeType {
    OVERALL,
    CATEGORY,
    MERCHANT,
}

data class PassbookBudgetMerchantOption(
    val merchantKey: String,
    val displayName: String,
)

@Composable
internal fun PassbookBudgetHeroStrip(
    overallProgress: PassbookBudgetProgress?,
    hasAnyBudget: Boolean,
    monthLabel: String,
    hideBalances: Boolean,
    onOpenBudgetEditor: () -> Unit,
    modifier: Modifier = Modifier,
    selectedAccountDisplayName: String? = null,
) {
    val activeAccountLabel = selectedAccountDisplayName?.trim()?.takeIf { it.isNotEmpty() }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (overallProgress != null) {
            OverallBudgetProgressContent(
                overallProgress = overallProgress,
                monthLabel = monthLabel,
                hideBalances = hideBalances,
                showScopeTitle = true,
                verticalSpacing = 4.dp,
                percentTextStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                statusTextStyle = MaterialTheme.typography.bodySmall,
                selectedAccountDisplayName = activeAccountLabel,
            )
            if (activeAccountLabel != null) {
                PassbookBudgetScopeNote(
                    text = stringResource(R.string.passbook_budget_account_scope_note, activeAccountLabel),
                    modifier = Modifier.testTag(PassbookBudgetTestTags.HERO_BUDGET_SCOPE_NOTE),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(
                onClick = onOpenBudgetEditor,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookBudgetTestTags.BUDGET_ACTION_BUTTON),
            ) {
                Text(
                    text =
                        stringResource(
                            if (hasAnyBudget) R.string.passbook_budget_edit_cta else R.string.passbook_budget_set_cta,
                        ),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Suppress("LongMethod", "LongParameterList")
@Composable
internal fun PassbookMonthlyBudgetSummaryCard(
    isMonthlyBudgetScope: Boolean,
    overallProgress: PassbookBudgetProgress?,
    hasAnyBudget: Boolean,
    monthLabel: String,
    hideBalances: Boolean,
    onOpenBudgetEditor: () -> Unit,
    onSwitchToMonth: () -> Unit,
    modifier: Modifier = Modifier,
    selectedAccountDisplayName: String? = null,
    monthlyIncomePaise: Long = 0L,
    totalCategoryBudgetedPaise: Long = 0L,
    leftToBudgetPaise: Long = 0L,
    isOverAllocated: Boolean = false,
) {
    val activeAccountLabel = selectedAccountDisplayName?.trim()?.takeIf { it.isNotEmpty() }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookBudgetTestTags.MONTHLY_BUDGET_SUMMARY_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (isMonthlyBudgetScope) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    SectionHeader(
                        title = stringResource(R.string.passbook_budget_overall_label),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    TextButton(
                        onClick = onOpenBudgetEditor,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(PassbookBudgetTestTags.BUDGET_ACTION_BUTTON),
                    ) {
                        Text(
                            text =
                                stringResource(
                                    if (hasAnyBudget) {
                                        R.string.passbook_budget_edit_cta
                                    } else {
                                        R.string.passbook_budget_set_cta
                                    },
                                ),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }

                if (activeAccountLabel != null) {
                    PassbookBudgetScopeNote(
                        text = stringResource(R.string.passbook_budget_account_scope_note, activeAccountLabel),
                        modifier = Modifier.testTag(PassbookBudgetTestTags.MONTHLY_BUDGET_SCOPE_NOTE),
                    )
                }

                PassbookLeftToBudgetStrip(
                    monthlyIncomePaise = monthlyIncomePaise,
                    totalCategoryBudgetedPaise = totalCategoryBudgetedPaise,
                    leftToBudgetPaise = leftToBudgetPaise,
                    isOverAllocated = isOverAllocated,
                    hideBalances = hideBalances,
                )

                if (overallProgress != null) {
                    OverallBudgetProgressContent(
                        overallProgress = overallProgress,
                        monthLabel = monthLabel,
                        hideBalances = hideBalances,
                        showScopeTitle = false,
                        verticalSpacing = 6.dp,
                        percentTextStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        statusTextStyle = MaterialTheme.typography.bodyMedium,
                        selectedAccountDisplayName = activeAccountLabel,
                    )
                } else {
                    Text(
                        text =
                            stringResource(
                                if (hasAnyBudget) {
                                    R.string.passbook_budget_summary_no_overall_prompt
                                } else {
                                    R.string.passbook_budget_summary_empty_prompt
                                },
                            ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag(PassbookBudgetTestTags.MONTHLY_BUDGET_EMPTY_PROMPT),
                    )
                }
            } else {
                SectionHeader(
                    title = stringResource(R.string.passbook_budget_overall_label),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(PassbookBudgetTestTags.NON_MONTHLY_BUDGET_SCOPE_NOTICE),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.passbook_budget_monthly_only_notice),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    PrivateSmsOutlinedButton(
                        onClick = onSwitchToMonth,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(PassbookBudgetTestTags.SWITCH_TO_MONTH_BUTTON),
                    ) {
                        Text(
                            text = stringResource(R.string.passbook_budget_switch_to_month_cta),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun OverallBudgetProgressContent(
    overallProgress: PassbookBudgetProgress,
    monthLabel: String,
    hideBalances: Boolean,
    showScopeTitle: Boolean,
    verticalSpacing: Dp,
    percentTextStyle: TextStyle,
    statusTextStyle: TextStyle,
    selectedAccountDisplayName: String? = null,
) {
    val spentDisplay = passbookMaskedAmountDisplay(overallProgress.spentPaise, hideBalances)
    val limitDisplay = passbookMaskedAmountDisplay(overallProgress.limitPaise, hideBalances)
    val statusLabel =
        budgetProgressStatusLabel(
            progress = overallProgress,
            spentVisualText = spentDisplay.visualText,
            limitVisualText = limitDisplay.visualText,
            hideBalances = hideBalances,
        )
    val scopeTitle = stringResource(R.string.passbook_budget_overall_label)
    val hasMonthOverride = overallProgress.isMonthOverride && monthLabel.isNotBlank()
    val headerLabel =
        when {
            showScopeTitle && hasMonthOverride ->
                "$scopeTitle · ${stringResource(R.string.passbook_budget_month_badge, monthLabel)}"
            showScopeTitle -> scopeTitle
            hasMonthOverride -> stringResource(R.string.passbook_budget_month_badge, monthLabel)
            else -> null
        }
    val progressCd =
        budgetProgressContentDescription(
            scopeTitle = scopeTitle,
            progress = overallProgress,
            spentSpokenText = spentDisplay.spokenText,
            limitSpokenText = limitDisplay.spokenText,
            hideBalances = hideBalances,
            selectedAccountDisplayName = selectedAccountDisplayName,
        )
    val indicatorColor = budgetProgressIndicatorColor(overallProgress.alertLevel)
    val statusColor = budgetProgressStatusColor(overallProgress.alertLevel, hideBalances)
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS)
                .passbookMaskedContainerSemantics(contentDescription = progressCd),
        verticalArrangement = Arrangement.spacedBy(verticalSpacing),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement =
                if (headerLabel != null) {
                    Arrangement.SpaceBetween
                } else {
                    Arrangement.End
                },
            verticalArrangement = Arrangement.spacedBy(2.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (headerLabel != null) {
                Text(
                    text = headerLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = passbookMaskedPercentLabel(overallProgress.utilizationPercent, hideBalances),
                style = percentTextStyle,
                color = passbookPrivacyStatusColor(hideBalances = hideBalances, visibleColor = indicatorColor),
            )
        }
        PassbookPrivacyGatedProgressBar(
            hideBalances = hideBalances,
            contentDescription = progressCd,
            progress = { overallProgress.utilizationRatio.coerceIn(0f, 1f) },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(8.dp),
            color = indicatorColor,
            markerFraction = overallProgress.elapsedCycleFraction,
            markerTestTag = PassbookBudgetTestTags.OVERALL_BUDGET_PACE_MARKER,
        )
        Text(
            text = statusLabel,
            style = statusTextStyle,
            color = statusColor,
        )
        val overallPaceCopy = budgetPaceLineCopy(progress = overallProgress, hideBalances = hideBalances)
        if (overallPaceCopy != null) {
            Text(
                text = overallPaceCopy.visualText,
                style = MaterialTheme.typography.labelSmall,
                color =
                    if (overallProgress.isPacingAhead) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                modifier = Modifier.testTag(PassbookBudgetTestTags.OVERALL_BUDGET_PACE_LINE),
            )
        }
        if (overallProgress.rolloverPolicy.isEnabled || overallProgress.carriedOverPaise != 0L) {
            PassbookBudgetRolloverBreakdownLine(
                baseLimitPaise = overallProgress.baseLimitPaise,
                carriedOverPaise = overallProgress.carriedOverPaise,
                effectiveLimitPaise = overallProgress.effectiveLimitPaise,
                hideBalances = hideBalances,
                modifier = Modifier.testTag(PassbookBudgetTestTags.OVERALL_BUDGET_ROLLOVER_BREAKDOWN),
            )
        }
    }
}

private data class BudgetAlertBannerCopy(
    val scopeLabel: String,
    val title: String,
    val visualBody: String,
    val spokenBody: String,
    val scopeNoteText: String?,
    val bannerCd: String?,
    val dismissCd: String,
)

@Composable
private fun resolveBudgetAlertBannerCopy(
    alert: PassbookBudgetAlertBanner,
    hideBalances: Boolean,
    activeAccountLabel: String?,
): BudgetAlertBannerCopy {
    val scopeLabel =
        alert.merchantLabel
            ?: alert.category?.let { stringResource(it.labelResId) }
            ?: alert.categoryLabel
            ?: stringResource(R.string.passbook_budget_overall_label)
    val isExceeded = alert.alertLevel == BudgetAlertLevel.EXCEEDED_100
    val spentDisplay = passbookMaskedAmountDisplay(alert.spentPaise, hideBalances)
    val limitDisplay = passbookMaskedAmountDisplay(alert.limitPaise, hideBalances)
    val title =
        when {
            hideBalances -> stringResource(R.string.passbook_budget_alert_masked_title, scopeLabel)
            isExceeded ->
                stringResource(R.string.passbook_budget_alert_exceeded_title, scopeLabel, alert.utilizationPercent)
            else ->
                stringResource(R.string.passbook_budget_alert_warning_title, scopeLabel, alert.utilizationPercent)
        }
    val (visualBody, spokenBody) =
        resolveBudgetAlertBody(
            alert = alert,
            hideBalances = hideBalances,
            isExceeded = isExceeded,
            spentDisplay = spentDisplay,
            limitDisplay = limitDisplay,
        )
    val scopeNoteText =
        activeAccountLabel?.let { accountLabel ->
            stringResource(R.string.passbook_budget_account_scope_note, accountLabel)
        }
    val bannerCd =
        scopeNoteText?.let { note ->
            stringResource(R.string.passbook_budget_alert_filtered_cd, title, spokenBody, note)
        }
    val dismissCd =
        if (activeAccountLabel != null) {
            stringResource(R.string.passbook_budget_alert_dismiss_filtered_cd, scopeLabel, activeAccountLabel)
        } else {
            stringResource(R.string.passbook_budget_alert_dismiss_cd, scopeLabel)
        }
    return BudgetAlertBannerCopy(
        scopeLabel = scopeLabel,
        title = title,
        visualBody = visualBody,
        spokenBody = spokenBody,
        scopeNoteText = scopeNoteText,
        bannerCd = bannerCd,
        dismissCd = dismissCd,
    )
}

@Suppress("LongMethod")
@Composable
internal fun PassbookBudgetAlertBannerItem(
    alert: PassbookBudgetAlertBanner,
    hideBalances: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    selectedAccountDisplayName: String? = null,
) {
    val activeAccountLabel = selectedAccountDisplayName?.trim()?.takeIf { it.isNotEmpty() }
    val isExceeded = alert.alertLevel == BudgetAlertLevel.EXCEEDED_100
    val containerColor =
        passbookPrivacyStatusColor(
            hideBalances = hideBalances,
            visibleColor =
                if (isExceeded) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.tertiaryContainer
                },
            maskedColor = MaterialTheme.colorScheme.surfaceVariant,
        )
    val contentColor =
        passbookPrivacyStatusColor(
            hideBalances = hideBalances,
            visibleColor =
                if (isExceeded) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onTertiaryContainer
                },
            maskedColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    val bannerIcon =
        when {
            hideBalances -> Icons.Outlined.Info
            isExceeded -> Icons.Outlined.ErrorOutline
            else -> Icons.Outlined.WarningAmber
        }
    val copy =
        resolveBudgetAlertBannerCopy(
            alert = alert,
            hideBalances = hideBalances,
            activeAccountLabel = activeAccountLabel,
        )

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookBudgetTestTags.alertBanner(alert.scopeKey)),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = bannerIcon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(20.dp),
            )
            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                            if (copy.bannerCd != null) {
                                contentDescription = copy.bannerCd
                            }
                        }.testTag(PassbookBudgetTestTags.alertStatus(alert.scopeKey)),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = copy.title,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = contentColor,
                )
                PassbookMaskedText(
                    visualText = copy.visualBody,
                    spokenText = copy.spokenBody,
                    isMasked = hideBalances,
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor,
                )
                if (copy.scopeNoteText != null) {
                    Text(
                        text = copy.scopeNoteText,
                        style = MaterialTheme.typography.labelSmall,
                        color = contentColor,
                        modifier = Modifier.testTag(PassbookBudgetTestTags.alertScopeNote(alert.scopeKey)),
                    )
                }
            }
            IconButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(PassbookBudgetTestTags.alertDismiss(alert.scopeKey)),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = copy.dismissCd,
                    tint = contentColor,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

internal data class PassbookBudgetCardRow(
    val progress: PassbookBudgetProgress,
    val label: String,
    val rowTestTag: String,
    val rolloverTestTag: String,
    val onClick: () -> Unit,
    val iconKey: String? = null,
    val colorToken: String? = null,
    val group: PassbookCategoryGroup? = null,
    @StringRes val labelResId: Int? = null,
)

@Suppress("LongMethod", "LongParameterList")
@Composable
private fun PassbookBudgetProgressCard(
    title: String,
    cardTestTag: String,
    scopeNoteTestTag: String,
    @StringRes scopeNoteResId: Int,
    rows: List<PassbookBudgetCardRow>,
    hideBalances: Boolean,
    selectedAccountDisplayName: String?,
    modifier: Modifier = Modifier,
) {
    val activeAccountLabel = selectedAccountDisplayName?.trim()?.takeIf { it.isNotEmpty() }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(cardTestTag),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (activeAccountLabel != null) {
                PassbookBudgetScopeNote(
                    text = stringResource(scopeNoteResId, activeAccountLabel),
                    modifier = Modifier.testTag(scopeNoteTestTag),
                )
            }
            val hasGroupedRows = remember(rows) { rows.any { it.group != null } }
            var lastGroupId: String? = null
            rows.forEach { row ->
                val rowGroup = row.group
                if (hasGroupedRows && rowGroup != null && rowGroup.id != lastGroupId) {
                    lastGroupId = rowGroup.id
                    PassbookCategoryGroupSectionHeader(group = rowGroup)
                }
                val rowLabel = row.labelResId?.let { stringResource(it) } ?: row.label
                val progress = row.progress
                val spentDisplay = passbookMaskedAmountDisplay(progress.spentPaise, hideBalances)
                val limitDisplay = passbookMaskedAmountDisplay(progress.limitPaise, hideBalances)
                val statusLabel =
                    budgetProgressStatusLabel(
                        progress = progress,
                        spentVisualText = spentDisplay.visualText,
                        limitVisualText = limitDisplay.visualText,
                        hideBalances = hideBalances,
                    )
                val rowCd =
                    budgetProgressContentDescription(
                        scopeTitle = rowLabel,
                        progress = progress,
                        spentSpokenText = spentDisplay.spokenText,
                        limitSpokenText = limitDisplay.spokenText,
                        hideBalances = hideBalances,
                        selectedAccountDisplayName = activeAccountLabel,
                    )
                val indicatorColor = budgetProgressIndicatorColor(progress.alertLevel)
                val statusColor = budgetProgressStatusColor(progress.alertLevel, hideBalances)
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(MaterialTheme.shapes.small)
                            .clickable(
                                role = Role.Button,
                                onClick = row.onClick,
                            ).padding(vertical = 4.dp)
                            .testTag(row.rowTestTag)
                            .passbookMaskedContainerSemantics(
                                contentDescription = rowCd,
                                role = Role.Button,
                            ),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val iconKey = row.iconKey
                            val colorToken = row.colorToken
                            if (iconKey != null && colorToken != null) {
                                PassbookCategoryIconBadge(
                                    iconKey = iconKey,
                                    colorToken = colorToken,
                                    badgeSize = 22.dp,
                                    iconSize = 13.dp,
                                )
                            }
                            Text(
                                text = rowLabel,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Text(
                            text = passbookMaskedPercentLabel(progress.utilizationPercent, hideBalances),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = passbookPrivacyStatusColor(hideBalances = hideBalances, visibleColor = indicatorColor),
                        )
                    }
                    PassbookPrivacyGatedProgressBar(
                        hideBalances = hideBalances,
                        contentDescription = rowCd,
                        progress = { progress.utilizationRatio.coerceIn(0f, 1f) },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(6.dp),
                        color = indicatorColor,
                        markerFraction = progress.elapsedCycleFraction,
                        markerTestTag = PassbookBudgetTestTags.paceMarker(progress.scopeKey),
                    )
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = statusColor,
                    )
                    val rowPaceCopy = budgetPaceLineCopy(progress = progress, hideBalances = hideBalances)
                    if (rowPaceCopy != null) {
                        Text(
                            text = rowPaceCopy.visualText,
                            style = MaterialTheme.typography.labelSmall,
                            color =
                                if (progress.isPacingAhead) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            modifier = Modifier.testTag(PassbookBudgetTestTags.paceLine(progress.scopeKey)),
                        )
                    }
                    if (progress.rolloverPolicy.isEnabled || progress.carriedOverPaise != 0L) {
                        PassbookBudgetRolloverBreakdownLine(
                            baseLimitPaise = progress.baseLimitPaise,
                            carriedOverPaise = progress.carriedOverPaise,
                            effectiveLimitPaise = progress.effectiveLimitPaise,
                            hideBalances = hideBalances,
                            modifier = Modifier.testTag(row.rolloverTestTag),
                        )
                    }
                }
            }
        }
    }
}

internal fun buildPassbookCategoryBudgetRows(
    categoryProgresses: List<PassbookBudgetProgress>,
    customCategoriesById: Map<String, PassbookCustomCategory>,
    customGroupsById: Map<String, PassbookCategoryGroup>,
    onClickCategory: (PassbookCategoryKey, PassbookExpenseCategory?) -> Unit,
): List<PassbookBudgetCardRow> =
    categoryProgresses
        .mapNotNull { progress ->
            val categoryKey = progress.categoryKey ?: progress.category?.let(PassbookCategoryKey::of) ?: return@mapNotNull null
            val builtIn = progress.category
            val resolvedCategory = resolvePassbookCategory(categoryKey, customCategoriesById)
            val resolvedGroup = resolvePassbookCategoryGroup(resolvedCategory.groupId, customGroupsById)
            val categoryLabel =
                builtIn?.label
                    ?: progress.categoryLabel
                    ?: return@mapNotNull null
            val rowTag =
                if (builtIn != null) {
                    PassbookBudgetTestTags.categoryRow(builtIn)
                } else {
                    PassbookBudgetTestTags.categoryRowByKey(categoryKey)
                }
            PassbookBudgetCardRow(
                progress = progress,
                label = categoryLabel,
                rowTestTag = rowTag,
                rolloverTestTag = PassbookBudgetTestTags.categoryRolloverBreakdown(progress.scopeKey),
                onClick = { onClickCategory(categoryKey, builtIn) },
                iconKey = resolvedCategory.iconKey,
                colorToken = resolvedCategory.colorToken,
                group = resolvedGroup,
                labelResId = builtIn?.labelResId,
            )
        }.sortedWith(
            compareBy<PassbookBudgetCardRow> { it.group?.sortOrder ?: Int.MAX_VALUE }
                .thenBy { it.group?.label.orEmpty() },
        )

internal fun buildPassbookMerchantBudgetRows(
    merchantProgresses: List<PassbookBudgetProgress>,
    onClickMerchant: (merchantKey: String, displayName: String) -> Unit,
): List<PassbookBudgetCardRow> =
    merchantProgresses.mapNotNull { progress ->
        val merchantKey = progress.merchantKey ?: return@mapNotNull null
        val merchantLabel =
            progress.merchantLabel?.trim()?.takeIf { it.isNotEmpty() }
                ?: PassbookBudgetCalculator.formatFallbackMerchantDisplayName(merchantKey)
        PassbookBudgetCardRow(
            progress = progress,
            label = merchantLabel,
            rowTestTag = PassbookBudgetTestTags.merchantRow(merchantKey),
            rolloverTestTag = PassbookBudgetTestTags.merchantRolloverBreakdown(progress.scopeKey),
            onClick = { onClickMerchant(merchantKey, merchantLabel) },
        )
    }

@Suppress("LongParameterList")
@Composable
internal fun PassbookCategoryBudgetsCard(
    categoryProgresses: List<PassbookBudgetProgress>,
    hideBalances: Boolean,
    onEditCategoryBudget: (PassbookExpenseCategory) -> Unit,
    modifier: Modifier = Modifier,
    onEditCategoryBudgetKey: ((PassbookCategoryKey) -> Unit)? = null,
    selectedAccountDisplayName: String? = null,
    customCategories: List<PassbookCustomCategory> = emptyList(),
    customCategoryGroups: List<PassbookCategoryGroup> = emptyList(),
) {
    val latestOnEditCategoryBudgetState = rememberUpdatedState(onEditCategoryBudget)
    val latestOnEditCategoryBudgetKeyState = rememberUpdatedState(onEditCategoryBudgetKey)
    val customCategoriesById =
        remember(customCategories) {
            indexPassbookCustomCategoriesById(customCategories)
        }
    val customGroupsById =
        remember(customCategoryGroups) {
            indexPassbookCategoryGroupsById(customCategoryGroups)
        }
    val rows =
        remember(categoryProgresses, customCategoriesById, customGroupsById) {
            buildPassbookCategoryBudgetRows(
                categoryProgresses = categoryProgresses,
                customCategoriesById = customCategoriesById,
                customGroupsById = customGroupsById,
                onClickCategory = { categoryKey, builtIn ->
                    val editByKey = latestOnEditCategoryBudgetKeyState.value
                    if (editByKey != null) {
                        editByKey(categoryKey)
                    } else if (builtIn != null) {
                        latestOnEditCategoryBudgetState.value(builtIn)
                    }
                },
            )
        }
    PassbookBudgetProgressCard(
        title = stringResource(R.string.passbook_budget_categories_title),
        cardTestTag = PassbookBudgetTestTags.CATEGORY_BUDGETS_CARD,
        scopeNoteTestTag = PassbookBudgetTestTags.CATEGORY_BUDGETS_SCOPE_NOTE,
        scopeNoteResId = R.string.passbook_budget_category_account_scope_note,
        rows = rows,
        hideBalances = hideBalances,
        selectedAccountDisplayName = selectedAccountDisplayName,
        modifier = modifier,
    )
}

@Composable
internal fun PassbookMerchantBudgetsCard(
    merchantProgresses: List<PassbookBudgetProgress>,
    hideBalances: Boolean,
    onEditMerchantBudget: (merchantKey: String, displayName: String) -> Unit,
    modifier: Modifier = Modifier,
    selectedAccountDisplayName: String? = null,
) {
    val latestOnEditMerchantBudgetState = rememberUpdatedState(onEditMerchantBudget)
    val rows =
        remember(merchantProgresses) {
            buildPassbookMerchantBudgetRows(
                merchantProgresses = merchantProgresses,
                onClickMerchant = { merchantKey, displayName ->
                    latestOnEditMerchantBudgetState.value(merchantKey, displayName)
                },
            )
        }
    PassbookBudgetProgressCard(
        title = stringResource(R.string.passbook_budget_merchants_title),
        cardTestTag = PassbookBudgetTestTags.MERCHANT_BUDGETS_CARD,
        scopeNoteTestTag = PassbookBudgetTestTags.MERCHANT_BUDGETS_SCOPE_NOTE,
        scopeNoteResId = R.string.passbook_budget_merchant_account_scope_note,
        rows = rows,
        hideBalances = hideBalances,
        selectedAccountDisplayName = selectedAccountDisplayName,
        modifier = modifier,
    )
}

private sealed interface BudgetEditorPendingDiscardAction {
    data object Dismiss : BudgetEditorPendingDiscardAction

    data class SwitchCategory(
        val targetCategoryKey: PassbookCategoryKey,
    ) : BudgetEditorPendingDiscardAction

    data class SwitchScopeType(
        val targetScopeType: PassbookBudgetScopeType,
    ) : BudgetEditorPendingDiscardAction

    data class SelectMerchant(
        val targetMerchantKey: String,
        val targetDisplayName: String,
    ) : BudgetEditorPendingDiscardAction
}

private data class MerchantFormBaseline(
    val formScopeKey: String,
    val monthOverride: PassbookBudgetConfig?,
    val recurring: PassbookBudgetConfig?,
)

@Suppress("LongMethod", "CyclomaticComplexMethod", "LongParameterList")
@Composable
internal fun PassbookBudgetEditorDialog(
    initialCategory: PassbookExpenseCategory?,
    monthLabel: String,
    activeYearMonth: String,
    existingBudgets: List<PassbookBudgetConfig>,
    hideBalances: Boolean,
    onDismiss: () -> Unit,
    onSave: (PassbookExpenseCategory?, Long, Boolean) -> Unit,
    onClear: (PassbookExpenseCategory?, Boolean) -> Unit,
    initialCategoryKey: PassbookCategoryKey? = initialCategory?.let(PassbookCategoryKey::of),
    customCategories: List<PassbookCustomCategory> = emptyList(),
    customCategoryGroups: List<PassbookCategoryGroup> = emptyList(),
    onSaveByKey: ((PassbookCategoryKey?, Long, Boolean) -> Unit)? = null,
    onClearByKey: ((PassbookCategoryKey?, Boolean) -> Unit)? = null,
    budgetAlertNotificationsEnabled: Boolean = true,
    onSetBudgetAlertNotificationsEnabled: ((Boolean) -> Unit)? = null,
    onRequestNotificationPermission: (((Boolean) -> Unit) -> Unit)? = null,
    selectedAccountDisplayName: String? = null,
    onClearAccountFilter: (() -> Unit)? = null,
    onSaveWithRollover: ((PassbookCategoryKey?, Long, Boolean, BudgetRolloverPolicy, String?) -> Unit)? = null,
    historicalSpendByYearMonth: Map<String, PassbookMonthlySpendSnapshot> = emptyMap(),
    rolloverHistory: RolloverHistoryResult? = null,
    initialMerchantKey: String? = null,
    initialMerchantDisplayName: String? = null,
    knownMerchants: List<PassbookBudgetMerchantOption> = emptyList(),
    onSaveForScope: ((String, Long, Boolean, BudgetRolloverPolicy, String?) -> Unit)? = null,
    onClearForScope: ((String, Boolean) -> Unit)? = null,
    warningThresholdsByScope: Map<String, Int> = emptyMap(),
    onSetWarningThreshold: ((String, Int?) -> Unit)? = null,
) {
    val activeAccountLabel = selectedAccountDisplayName?.trim()?.takeIf { it.isNotEmpty() }
    val normalizedInitialMerchantKey =
        initialMerchantKey?.let(PassbookMonthlyBudgetEntity::normalizeMerchantKey)?.takeIf { it.isNotEmpty() }
    val initialScopeType =
        when {
            normalizedInitialMerchantKey != null -> PassbookBudgetScopeType.MERCHANT
            initialCategoryKey != null -> PassbookBudgetScopeType.CATEGORY
            else -> PassbookBudgetScopeType.OVERALL
        }
    val initialMerchantText =
        remember(normalizedInitialMerchantKey, initialMerchantDisplayName, knownMerchants) {
            if (normalizedInitialMerchantKey == null) {
                ""
            } else {
                initialMerchantDisplayName?.trim()?.takeIf { it.isNotEmpty() }
                    ?: knownMerchants.firstOrNull { it.merchantKey == normalizedInitialMerchantKey }?.displayName
                    ?: PassbookBudgetCalculator.formatFallbackMerchantDisplayName(normalizedInitialMerchantKey)
            }
        }
    var scopeType by remember(initialScopeType) { mutableStateOf(initialScopeType) }
    var selectedCategoryKey by remember(initialCategoryKey, initialScopeType) {
        mutableStateOf(if (initialScopeType == PassbookBudgetScopeType.CATEGORY) initialCategoryKey else null)
    }
    var selectedKnownMerchantKey by remember(normalizedInitialMerchantKey) {
        mutableStateOf(normalizedInitialMerchantKey)
    }
    var merchantInput by remember(initialMerchantText) { mutableStateOf(initialMerchantText) }
    var merchantSearchQuery by remember(initialScopeType) { mutableStateOf("") }
    var merchantSelectionToken by remember(initialScopeType) { mutableIntStateOf(0) }
    var showMerchantError by remember(scopeType) { mutableStateOf(false) }
    var lockedMerchantFormBaseline by remember(scopeType, merchantSelectionToken) {
        mutableStateOf<MerchantFormBaseline?>(null)
    }

    val normalizedMerchantKey =
        remember(merchantInput, selectedKnownMerchantKey, knownMerchants) {
            val explicitKey = selectedKnownMerchantKey
            if (explicitKey != null) {
                explicitKey
            } else {
                val trimmed = merchantInput.trim()
                val exactKnown =
                    trimmed.takeIf { it.isNotEmpty() }?.let { query ->
                        knownMerchants.firstOrNull { it.displayName.equals(query, ignoreCase = true) }
                    }
                exactKnown?.let { option ->
                    PassbookMonthlyBudgetEntity.normalizeMerchantKey(option.merchantKey).ifEmpty { option.merchantKey }
                } ?: PassbookMonthlyBudgetEntity.normalizeMerchantKey(merchantInput)
            }
        }
    val selectedScopeKey =
        when (scopeType) {
            PassbookBudgetScopeType.OVERALL -> PassbookMonthlyBudgetEntity.SCOPE_OVERALL
            PassbookBudgetScopeType.CATEGORY ->
                selectedCategoryKey?.let { PassbookMonthlyBudgetEntity.categoryScopeKey(it.rawKey) }
                    ?: PassbookMonthlyBudgetEntity.SCOPE_OVERALL
            PassbookBudgetScopeType.MERCHANT ->
                normalizedMerchantKey
                    .takeIf { it.isNotEmpty() }
                    ?.let(PassbookMonthlyBudgetEntity::merchantScopeKey)
                    .orEmpty()
        }
    val existingMonthOverride =
        remember(selectedScopeKey, activeYearMonth, existingBudgets) {
            if (selectedScopeKey.isBlank()) {
                null
            } else {
                val canonicalSelected = PassbookMonthlyBudgetEntity.canonicalizeScopeKey(selectedScopeKey)
                activeYearMonth.takeIf { it.isNotBlank() }?.let { ym ->
                    existingBudgets.firstOrNull {
                        PassbookMonthlyBudgetEntity.canonicalizeScopeKey(it.scopeKey) == canonicalSelected &&
                            it.yearMonth == ym
                    }
                }
            }
        }
    val existingRecurring =
        remember(selectedScopeKey, existingBudgets) {
            if (selectedScopeKey.isBlank()) {
                null
            } else {
                val canonicalSelected = PassbookMonthlyBudgetEntity.canonicalizeScopeKey(selectedScopeKey)
                existingBudgets.firstOrNull {
                    PassbookMonthlyBudgetEntity.canonicalizeScopeKey(it.scopeKey) == canonicalSelected &&
                        it.yearMonth == PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
                }
            }
        }
    val activeMerchantBaseline =
        if (scopeType == PassbookBudgetScopeType.MERCHANT) lockedMerchantFormBaseline else null
    val formMonthOverride =
        if (activeMerchantBaseline != null) activeMerchantBaseline.monthOverride else existingMonthOverride
    val formRecurring =
        if (activeMerchantBaseline != null) activeMerchantBaseline.recurring else existingRecurring
    val editorFormScopeKey =
        when (scopeType) {
            PassbookBudgetScopeType.MERCHANT ->
                activeMerchantBaseline?.formScopeKey
                    ?: (existingMonthOverride ?: existingRecurring)?.let {
                        PassbookMonthlyBudgetEntity.canonicalizeScopeKey(it.scopeKey)
                    }
                    ?: "MERCHANT_DRAFT_$merchantSelectionToken"
            PassbookBudgetScopeType.OVERALL,
            PassbookBudgetScopeType.CATEGORY,
            -> selectedScopeKey
        }
    val lockMerchantBaselineIfNeeded: () -> Unit = {
        if (scopeType == PassbookBudgetScopeType.MERCHANT && lockedMerchantFormBaseline == null) {
            lockedMerchantFormBaseline =
                MerchantFormBaseline(
                    formScopeKey = editorFormScopeKey,
                    monthOverride = existingMonthOverride,
                    recurring = existingRecurring,
                )
        }
    }
    val initialMonthOnly = formMonthOverride != null
    var monthOnly by remember(editorFormScopeKey, formMonthOverride) {
        mutableStateOf(initialMonthOnly)
    }
    val currentConfig = if (monthOnly) existingMonthOverride else existingRecurring
    val formCurrentConfig = if (monthOnly) formMonthOverride else formRecurring
    val effectiveFormSavedConfig = formCurrentConfig ?: formMonthOverride ?: formRecurring
    val effectiveSavedConfig = currentConfig ?: existingMonthOverride ?: existingRecurring
    val initialRolloverPolicy = effectiveFormSavedConfig?.rolloverPolicy ?: BudgetRolloverPolicy.NONE
    var selectedRolloverPolicy by remember(editorFormScopeKey, monthOnly, initialRolloverPolicy) {
        mutableStateOf(initialRolloverPolicy)
    }
    val canonicalSelectedScopeKey =
        remember(selectedScopeKey) {
            if (selectedScopeKey.isBlank()) "" else PassbookMonthlyBudgetEntity.canonicalizeScopeKey(selectedScopeKey)
        }
    val initialWarningThresholdPercent =
        remember(canonicalSelectedScopeKey, warningThresholdsByScope, effectiveFormSavedConfig) {
            val configured =
                if (canonicalSelectedScopeKey.isBlank()) {
                    null
                } else {
                    warningThresholdsByScope[canonicalSelectedScopeKey]
                }
            PassbookBudgetCalculator.normalizeWarningThresholdPercent(
                configured ?: effectiveFormSavedConfig?.warningThresholdPercent,
            )
        }
    var selectedWarningThresholdPercent by remember(editorFormScopeKey, initialWarningThresholdPercent) {
        mutableIntStateOf(initialWarningThresholdPercent)
    }
    val effectiveSnapshots = rolloverHistory?.snapshotsByYearMonth ?: historicalSpendByYearMonth
    val effectiveLoadedLookbackMonths =
        remember(rolloverHistory, historicalSpendByYearMonth) {
            rolloverHistory?.loadedLookbackMonths
                ?: historicalSpendByYearMonth.keys
                    .mapNotNull { raw -> runCatching { java.time.YearMonth.parse(raw) }.getOrNull() }
                    .toSet()
        }
    val autoFillSuggestions =
        remember(selectedScopeKey, activeYearMonth, effectiveSnapshots, effectiveLoadedLookbackMonths) {
            BudgetRolloverHistoryResolver.resolveAutoFillSuggestions(
                scopeKey = selectedScopeKey,
                activeYearMonth = activeYearMonth,
                historicalSpendByYearMonth = effectiveSnapshots,
                loadedLookbackMonths = effectiveLoadedLookbackMonths.takeIf { it.isNotEmpty() },
            )
        }
    val resolvedRolloverStartYearMonth =
        if (selectedRolloverPolicy.isEnabled) {
            effectiveSavedConfig?.rolloverStartYearMonth?.trim()?.takeIf { it.isNotEmpty() }
                ?: activeYearMonth.takeIf { it.isNotBlank() }
        } else {
            null
        }
    val amountState =
        rememberPassbookPrivacyAmountState(
            savedPaise = effectiveFormSavedConfig?.limitPaise,
            hideBalances = hideBalances,
            editorFormScopeKey,
            monthOnly,
        )
    var showAmountError by remember(editorFormScopeKey, monthOnly) { mutableStateOf(false) }
    var autoFillStatusPaise by remember(editorFormScopeKey, monthOnly) { mutableStateOf<Long?>(null) }
    var autoFillAnnouncementNonce by remember(editorFormScopeKey, monthOnly) { mutableIntStateOf(0) }
    val autoFillStatusMessage = passbookBudgetAutoFillStatusMessage(autoFillStatusPaise, hideBalances)
    var alertsEnabled by remember(budgetAlertNotificationsEnabled) {
        mutableStateOf(budgetAlertNotificationsEnabled)
    }
    var permissionDeniedInSession by remember { mutableStateOf(false) }
    val notificationPermissionGuard =
        rememberNotificationPermissionGuard(
            onRequestPermission = onRequestNotificationPermission,
        )
    LaunchedEffect(notificationPermissionGuard.canPostNotifications) {
        if (notificationPermissionGuard.canPostNotifications) {
            permissionDeniedInSession = false
        }
    }
    val showPermissionBlockedBanner =
        !notificationPermissionGuard.canPostNotifications &&
            (alertsEnabled || permissionDeniedInSession)
    var showClearConfirm by remember { mutableStateOf(false) }
    var pendingDiscardAction by remember { mutableStateOf<BudgetEditorPendingDiscardAction?>(null) }

    val hasUnsavedChanges =
        monthOnly != initialMonthOnly ||
            selectedRolloverPolicy != initialRolloverPolicy ||
            selectedWarningThresholdPercent != initialWarningThresholdPercent ||
            amountState.isDirty

    val requestDismiss: () -> Unit = {
        if (hasUnsavedChanges) {
            pendingDiscardAction = BudgetEditorPendingDiscardAction.Dismiss
        } else {
            onDismiss()
        }
    }

    val applyScopeTypeChange: (PassbookBudgetScopeType) -> Unit = { targetType ->
        scopeType = targetType
        showMerchantError = false
        showAmountError = false
        when (targetType) {
            PassbookBudgetScopeType.OVERALL -> selectedCategoryKey = null
            PassbookBudgetScopeType.CATEGORY -> {
                if (selectedCategoryKey == null) {
                    selectedCategoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.entries.first())
                }
            }
            PassbookBudgetScopeType.MERCHANT -> Unit
        }
    }

    val selectedScopeLabel =
        when (scopeType) {
            PassbookBudgetScopeType.MERCHANT ->
                merchantInput.trim().ifEmpty {
                    stringResource(R.string.passbook_budget_dialog_scope_merchant)
                }
            PassbookBudgetScopeType.CATEGORY ->
                selectedCategoryKey?.let { key ->
                    key.builtInOrNull?.let { stringResource(it.labelResId) }
                        ?: customCategories.firstOrNull { it.key == key }?.label
                } ?: stringResource(R.string.passbook_budget_dialog_scope_overall)
            PassbookBudgetScopeType.OVERALL -> stringResource(R.string.passbook_budget_dialog_scope_overall)
        }

    PassbookManualEntryFormShell(
        title = stringResource(R.string.passbook_budget_dialog_title),
        sheetTestTag = PassbookBudgetTestTags.BUDGET_EDITOR_DIALOG,
        onRequestDismiss = requestDismiss,
        onPrimaryActionClick = {
            val missingMerchant =
                scopeType == PassbookBudgetScopeType.MERCHANT && selectedScopeKey.isBlank()
            val paise = amountState.resolveRequiredPaise()
            if (missingMerchant) {
                showMerchantError = true
            }
            if (paise == null) {
                showAmountError = true
            }
            if (!missingMerchant && paise != null) {
                if (scopeType == PassbookBudgetScopeType.MERCHANT) {
                    onSaveForScope?.invoke(
                        selectedScopeKey,
                        paise,
                        monthOnly,
                        selectedRolloverPolicy,
                        resolvedRolloverStartYearMonth,
                    )
                } else if (onSaveWithRollover != null) {
                    onSaveWithRollover(
                        selectedCategoryKey,
                        paise,
                        monthOnly,
                        selectedRolloverPolicy,
                        resolvedRolloverStartYearMonth,
                    )
                } else if (onSaveByKey != null) {
                    onSaveByKey(selectedCategoryKey, paise, monthOnly)
                } else if (onSaveForScope != null) {
                    onSaveForScope(
                        selectedScopeKey,
                        paise,
                        monthOnly,
                        selectedRolloverPolicy,
                        resolvedRolloverStartYearMonth,
                    )
                } else {
                    onSave(selectedCategoryKey?.builtInOrNull, paise, monthOnly)
                }
                if (selectedScopeKey.isNotBlank()) {
                    onSetWarningThreshold?.invoke(
                        selectedScopeKey,
                        selectedWarningThresholdPercent.takeIf {
                            it != PassbookBudgetCalculator.DEFAULT_WARNING_THRESHOLD_PERCENT
                        },
                    )
                }
                onDismiss()
            }
        },
        cancelButtonTestTag = PassbookBudgetTestTags.BUDGET_CANCEL_BUTTON,
        primaryButtonTestTag = PassbookBudgetTestTags.BUDGET_SAVE_BUTTON,
        showDiscardConfirm = pendingDiscardAction != null,
        onKeepEditing = { pendingDiscardAction = null },
        onDiscardChanges = {
            val action = pendingDiscardAction
            pendingDiscardAction = null
            when (action) {
                BudgetEditorPendingDiscardAction.Dismiss -> onDismiss()
                is BudgetEditorPendingDiscardAction.SwitchCategory -> {
                    selectedCategoryKey = action.targetCategoryKey
                    scopeType = PassbookBudgetScopeType.CATEGORY
                }
                is BudgetEditorPendingDiscardAction.SwitchScopeType -> {
                    applyScopeTypeChange(action.targetScopeType)
                }
                is BudgetEditorPendingDiscardAction.SelectMerchant -> {
                    selectedKnownMerchantKey = action.targetMerchantKey
                    merchantInput = action.targetDisplayName
                    merchantSelectionToken += 1
                    showMerchantError = false
                }
                null -> Unit
            }
        },
        showDeleteButton = currentConfig != null,
        deleteButtonLabel = stringResource(R.string.passbook_budget_dialog_clear),
        deleteButtonTestTag = PassbookBudgetTestTags.BUDGET_CLEAR_BUTTON,
        onDeleteClick = { showClearConfirm = true },
        primaryActionLabel = stringResource(R.string.passbook_budget_dialog_save),
    ) {
        if (activeAccountLabel != null) {
            PassbookBudgetEditorScopeNotice(
                accountLabel = activeAccountLabel,
                onClearAccountFilter = onClearAccountFilter,
            )
        }
        PassbookBudgetScopeTypeSelector(
            selectedScopeType = scopeType,
            onSelectScopeType = { targetType ->
                if (targetType != scopeType) {
                    if (hasUnsavedChanges) {
                        pendingDiscardAction = BudgetEditorPendingDiscardAction.SwitchScopeType(targetType)
                    } else {
                        applyScopeTypeChange(targetType)
                    }
                }
            },
        )
        when (scopeType) {
            PassbookBudgetScopeType.OVERALL -> Unit
            PassbookBudgetScopeType.CATEGORY -> {
                PassbookCategoryRadioSelector(
                    sectionTitle = stringResource(R.string.passbook_budget_dialog_scope_label),
                    nullOptionLabel = null,
                    selectedCategoryKey = selectedCategoryKey,
                    onSelectCategoryKey = { targetCategoryKey ->
                        if (targetCategoryKey != null && targetCategoryKey != selectedCategoryKey) {
                            if (hasUnsavedChanges) {
                                pendingDiscardAction = BudgetEditorPendingDiscardAction.SwitchCategory(targetCategoryKey)
                            } else {
                                selectedCategoryKey = targetCategoryKey
                            }
                        }
                    },
                    customCategories = customCategories,
                    customCategoryGroups = customCategoryGroups,
                    nullOptionTestTag = null,
                    builtInCategoryTestTag = PassbookBudgetTestTags::scopeChip,
                    customCategoryTestTag = PassbookBudgetTestTags::scopeChipByKey,
                )
            }
            PassbookBudgetScopeType.MERCHANT -> {
                PassbookBudgetMerchantSelector(
                    knownMerchants = knownMerchants,
                    searchQuery = merchantSearchQuery,
                    onSearchQueryChange = { merchantSearchQuery = it },
                    merchantInput = merchantInput,
                    onMerchantInputChange = { next ->
                        merchantInput = next
                        selectedKnownMerchantKey = null
                        showMerchantError = false
                    },
                    selectedMerchantKey = normalizedMerchantKey,
                    onSelectKnownMerchant = { option ->
                        val targetMerchantKey =
                            PassbookMonthlyBudgetEntity
                                .normalizeMerchantKey(option.merchantKey)
                                .ifEmpty { option.merchantKey.trim() }
                        if (targetMerchantKey != normalizedMerchantKey) {
                            if (hasUnsavedChanges) {
                                pendingDiscardAction =
                                    BudgetEditorPendingDiscardAction.SelectMerchant(
                                        targetMerchantKey = targetMerchantKey,
                                        targetDisplayName = option.displayName,
                                    )
                            } else {
                                selectedKnownMerchantKey = targetMerchantKey
                                merchantInput = option.displayName
                                merchantSelectionToken += 1
                                showMerchantError = false
                            }
                        }
                    },
                    showError = showMerchantError,
                )
            }
        }

        PassbookPrivacyAmountField(
            state = amountState,
            label = stringResource(R.string.passbook_budget_dialog_amount_label),
            placeholder = stringResource(R.string.passbook_budget_dialog_amount_placeholder),
            privacyHint =
                stringResource(
                    if (amountState.pendingMaskedPaise != null) {
                        R.string.passbook_budget_privacy_autofill_hint
                    } else {
                        R.string.passbook_budget_privacy_preserved_hint
                    },
                ),
            revealContentDescription = stringResource(R.string.passbook_budget_privacy_reveal_cd),
            hideContentDescription = stringResource(R.string.passbook_budget_privacy_hide_cd),
            errorMessage =
                if (showAmountError) {
                    stringResource(R.string.passbook_budget_dialog_amount_error)
                } else {
                    null
                },
            onUserValueChange = {
                lockMerchantBaselineIfNeeded()
                showAmountError = false
                autoFillStatusPaise = null
            },
            inputTestTag = PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT,
            errorTestTag = PassbookBudgetTestTags.BUDGET_AMOUNT_ERROR,
            revealButtonTestTag = PassbookBudgetTestTags.BUDGET_AMOUNT_REVEAL_BUTTON,
            hintTestTag = PassbookBudgetTestTags.BUDGET_AMOUNT_PRIVACY_HINT,
            modifier = Modifier.fillMaxWidth(),
        )

        if (autoFillSuggestions.hasAnySuggestion) {
            PassbookBudgetAutoFillRow(
                suggestions = autoFillSuggestions,
                hideBalances = hideBalances,
                onApplyPaise = { paise ->
                    lockMerchantBaselineIfNeeded()
                    amountState.applySuggestedPaise(paise)
                    showAmountError = false
                    autoFillStatusPaise = paise
                    autoFillAnnouncementNonce += 1
                },
            )
            key(autoFillAnnouncementNonce) {
                PoliteStatusAnnouncement(
                    announcement = autoFillStatusMessage,
                    modifier = Modifier.testTag(PassbookBudgetTestTags.BUDGET_AUTOFILL_STATUS_ANNOUNCEMENT),
                )
            }
        }

        if (monthLabel.isNotBlank() && activeYearMonth.isNotBlank()) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(
                            value = monthOnly,
                            onValueChange = {
                                lockMerchantBaselineIfNeeded()
                                monthOnly = it
                            },
                            role = Role.Checkbox,
                        ).testTag(PassbookBudgetTestTags.BUDGET_MONTH_ONLY_CHECKBOX),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Checkbox(
                    checked = monthOnly,
                    onCheckedChange = null,
                )
                Text(
                    text = stringResource(R.string.passbook_budget_dialog_month_only, monthLabel),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            Text(
                text = stringResource(R.string.passbook_budget_dialog_recurring_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        PassbookBudgetRolloverSelector(
            selectedPolicy = selectedRolloverPolicy,
            onSelectPolicy = {
                lockMerchantBaselineIfNeeded()
                selectedRolloverPolicy = it
            },
        )

        PassbookBudgetWarningThresholdSelector(
            selectedThresholdPercent = selectedWarningThresholdPercent,
            onSelectThresholdPercent = {
                lockMerchantBaselineIfNeeded()
                selectedWarningThresholdPercent = it
            },
        )

        if (selectedRolloverPolicy.isEnabled && selectedScopeKey.isNotBlank()) {
            val previewBaseLimitPaise = amountState.resolveRequiredPaise() ?: effectiveSavedConfig?.limitPaise
            if (previewBaseLimitPaise != null && previewBaseLimitPaise > 0L) {
                val previewCarryoverPaise =
                    remember(
                        selectedScopeKey,
                        activeYearMonth,
                        selectedRolloverPolicy,
                        resolvedRolloverStartYearMonth,
                        existingBudgets,
                        effectiveSnapshots,
                        effectiveLoadedLookbackMonths,
                    ) {
                        PassbookBudgetCalculator.previewCarryoverPaise(
                            scopeKey = selectedScopeKey,
                            activeYearMonth = activeYearMonth,
                            candidateRolloverPolicy = selectedRolloverPolicy,
                            candidateStartYearMonth = resolvedRolloverStartYearMonth,
                            budgets = existingBudgets,
                            historicalSpendByYearMonth = effectiveSnapshots,
                            loadedLookbackMonths = effectiveLoadedLookbackMonths,
                        )
                    }
                PassbookBudgetRolloverPreview(
                    baseLimitPaise = previewBaseLimitPaise,
                    carriedOverPaise = previewCarryoverPaise,
                    startMonthLabel = resolvedRolloverStartYearMonth ?: monthLabel.takeIf { it.isNotBlank() },
                    hideBalances = hideBalances,
                )
            }
        }

        val alertsToggleCd =
            stringResource(
                if (alertsEnabled) {
                    R.string.passbook_budget_alerts_toggle_on_cd
                } else {
                    R.string.passbook_budget_alerts_toggle_off_cd
                },
            )
        PrivateSmsToggleRow(
            title = stringResource(R.string.passbook_budget_alerts_toggle_title),
            subtitle = stringResource(R.string.passbook_budget_alerts_toggle_subtitle),
            checked = alertsEnabled,
            onCheckedChange = { nextEnabled ->
                if (!nextEnabled) {
                    permissionDeniedInSession = false
                    alertsEnabled = false
                    onSetBudgetAlertNotificationsEnabled?.invoke(false)
                } else {
                    notificationPermissionGuard.requestPermission { granted ->
                        if (granted) {
                            permissionDeniedInSession = false
                            alertsEnabled = true
                            onSetBudgetAlertNotificationsEnabled?.invoke(true)
                        } else {
                            permissionDeniedInSession = true
                            alertsEnabled = false
                        }
                    }
                }
            },
            modifier =
                Modifier
                    .semantics { contentDescription = alertsToggleCd }
                    .testTag(PassbookBudgetTestTags.BUDGET_ALERT_NOTIFICATIONS_TOGGLE),
        )

        if (showPermissionBlockedBanner) {
            NotificationPermissionBlockedBanner(
                message = stringResource(R.string.passbook_budget_alerts_permission_blocked),
                onOpenSettings = notificationPermissionGuard::openSettings,
                bannerTestTag = PassbookBudgetTestTags.BUDGET_ALERT_PERMISSION_BANNER,
                settingsButtonTestTag = PassbookBudgetTestTags.BUDGET_ALERT_OPEN_SETTINGS_BUTTON,
            )
        }
    }

    if (showClearConfirm) {
        val clearImpactSummary =
            if (monthOnly && monthLabel.isNotBlank()) {
                stringResource(R.string.passbook_budget_clear_confirm_impact_month, selectedScopeLabel, monthLabel)
            } else {
                stringResource(R.string.passbook_budget_clear_confirm_impact_recurring, selectedScopeLabel)
            }
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.passbook_budget_clear_confirm_title),
            impactSummary = clearImpactSummary,
            confirmLabel = stringResource(R.string.passbook_budget_clear_confirm_action),
            cancelLabel = stringResource(R.string.passbook_cancel),
            onConfirm = {
                showClearConfirm = false
                if (scopeType == PassbookBudgetScopeType.MERCHANT) {
                    if (selectedScopeKey.isNotBlank()) {
                        onClearForScope?.invoke(selectedScopeKey, monthOnly)
                    }
                } else if (onClearByKey != null) {
                    onClearByKey(selectedCategoryKey, monthOnly)
                } else if (onClearForScope != null) {
                    onClearForScope(selectedScopeKey, monthOnly)
                } else {
                    onClear(selectedCategoryKey?.builtInOrNull, monthOnly)
                }
                onDismiss()
            },
            onDismiss = { showClearConfirm = false },
            dialogTestTag = PassbookBudgetTestTags.BUDGET_CLEAR_CONFIRM_DIALOG,
            confirmTestTag = PassbookBudgetTestTags.BUDGET_CLEAR_CONFIRM_BUTTON,
            dismissTestTag = PassbookBudgetTestTags.BUDGET_CLEAR_DISMISS_BUTTON,
        )
    }
}

@Composable
private fun PassbookBudgetScopeTypeSelector(
    selectedScopeType: PassbookBudgetScopeType,
    onSelectScopeType: (PassbookBudgetScopeType) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SectionHeader(
            title = stringResource(R.string.passbook_budget_dialog_scope_type_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PrivateSmsSingleSelectChipGroup(
            layout = SingleSelectChipLayout.FlowWrap,
            horizontalSpacing = 8.dp,
            verticalSpacing = 6.dp,
        ) {
            PassbookBudgetScopeType.entries.forEach { type ->
                val labelRes =
                    when (type) {
                        PassbookBudgetScopeType.OVERALL -> R.string.passbook_budget_dialog_scope_overall
                        PassbookBudgetScopeType.CATEGORY -> R.string.passbook_budget_dialog_scope_category
                        PassbookBudgetScopeType.MERCHANT -> R.string.passbook_budget_dialog_scope_merchant
                    }
                RadioChip(
                    selected = selectedScopeType == type,
                    onClick = { onSelectScopeType(type) },
                    label = { Text(stringResource(labelRes)) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookBudgetTestTags.scopeTypeChip(type)),
                )
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun PassbookBudgetMerchantSelector(
    knownMerchants: List<PassbookBudgetMerchantOption>,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    merchantInput: String,
    onMerchantInputChange: (String) -> Unit,
    selectedMerchantKey: String,
    onSelectKnownMerchant: (PassbookBudgetMerchantOption) -> Unit,
    showError: Boolean,
    modifier: Modifier = Modifier,
) {
    val normalizedQuery = searchQuery.trim().lowercase(Locale.ROOT)
    val filteredMerchants =
        remember(knownMerchants, normalizedQuery) {
            if (normalizedQuery.isEmpty()) {
                knownMerchants.take(12)
            } else {
                knownMerchants
                    .filter { option ->
                        option.displayName.lowercase(Locale.ROOT).contains(normalizedQuery) ||
                            option.merchantKey.contains(normalizedQuery)
                    }.take(12)
            }
        }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (knownMerchants.isNotEmpty()) {
            PrivateSmsSearchField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                label = stringResource(R.string.passbook_budget_dialog_merchant_search_label),
                placeholder = stringResource(R.string.passbook_budget_dialog_merchant_search_placeholder),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookBudgetTestTags.BUDGET_MERCHANT_SEARCH_INPUT),
            )
            if (filteredMerchants.isNotEmpty()) {
                PrivateSmsSingleSelectChipGroup(
                    layout = SingleSelectChipLayout.FlowWrap,
                    horizontalSpacing = 8.dp,
                    verticalSpacing = 6.dp,
                ) {
                    filteredMerchants.forEach { option ->
                        val canonicalOptionKey =
                            PassbookMonthlyBudgetEntity
                                .normalizeMerchantKey(option.merchantKey)
                                .ifEmpty { option.merchantKey }
                        RadioChip(
                            selected = selectedMerchantKey == canonicalOptionKey || selectedMerchantKey == option.merchantKey,
                            onClick = { onSelectKnownMerchant(option) },
                            label = { Text(option.displayName) },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(PassbookBudgetTestTags.merchantOptionChip(option.merchantKey)),
                        )
                    }
                }
            } else if (normalizedQuery.isNotEmpty()) {
                AccessibleInlineStatusText(
                    text = stringResource(R.string.passbook_budget_dialog_merchant_no_matches),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        PrivateSmsLabeledTextField(
            value = merchantInput,
            onValueChange = onMerchantInputChange,
            label = stringResource(R.string.passbook_budget_dialog_merchant_custom_label),
            placeholder = stringResource(R.string.passbook_budget_dialog_merchant_custom_placeholder),
            singleLine = true,
            isError = showError,
            errorMessage =
                if (showError) {
                    stringResource(R.string.passbook_budget_dialog_merchant_error)
                } else {
                    null
                },
            errorTestTag = PassbookBudgetTestTags.BUDGET_MERCHANT_ERROR,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(PassbookBudgetTestTags.BUDGET_MERCHANT_CUSTOM_INPUT),
        )
    }
}

@Composable
private fun PassbookBudgetRolloverBreakdownLine(
    baseLimitPaise: Long,
    carriedOverPaise: Long,
    effectiveLimitPaise: Long,
    hideBalances: Boolean,
    modifier: Modifier = Modifier,
) {
    val copy =
        budgetRolloverBreakdownCopy(
            baseLimitPaise = baseLimitPaise,
            carriedOverPaise = carriedOverPaise,
            effectiveLimitPaise = effectiveLimitPaise,
            hideBalances = hideBalances,
        )
    Text(
        text = copy.visualText,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

@Composable
private fun PassbookBudgetRolloverSelector(
    selectedPolicy: BudgetRolloverPolicy,
    onSelectPolicy: (BudgetRolloverPolicy) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SectionHeader(
            title = stringResource(R.string.passbook_budget_rollover_section_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PrivateSmsSingleSelectChipGroup(
            layout = SingleSelectChipLayout.FlowWrap,
            horizontalSpacing = 8.dp,
            verticalSpacing = 6.dp,
        ) {
            BudgetRolloverPolicy.entries.forEach { policy ->
                val labelRes =
                    when (policy) {
                        BudgetRolloverPolicy.NONE -> R.string.passbook_budget_rollover_policy_none
                        BudgetRolloverPolicy.SURPLUS_ONLY -> R.string.passbook_budget_rollover_policy_surplus_only
                        BudgetRolloverPolicy.SURPLUS_AND_DEFICIT ->
                            R.string.passbook_budget_rollover_policy_surplus_and_deficit
                    }
                RadioChip(
                    selected = selectedPolicy == policy,
                    onClick = { onSelectPolicy(policy) },
                    label = { Text(stringResource(labelRes)) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookBudgetTestTags.rolloverPolicyChip(policy)),
                )
            }
        }
        val descriptionRes =
            when (selectedPolicy) {
                BudgetRolloverPolicy.NONE -> R.string.passbook_budget_rollover_desc_none
                BudgetRolloverPolicy.SURPLUS_ONLY -> R.string.passbook_budget_rollover_desc_surplus_only
                BudgetRolloverPolicy.SURPLUS_AND_DEFICIT -> R.string.passbook_budget_rollover_desc_surplus_and_deficit
            }
        Text(
            text = stringResource(descriptionRes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PassbookBudgetRolloverPreview(
    baseLimitPaise: Long,
    carriedOverPaise: Long,
    startMonthLabel: String?,
    hideBalances: Boolean,
    modifier: Modifier = Modifier,
) {
    val effectiveLimitPaise = max(0L, baseLimitPaise + carriedOverPaise)
    val copy =
        budgetRolloverBreakdownCopy(
            baseLimitPaise = baseLimitPaise,
            carriedOverPaise = carriedOverPaise,
            effectiveLimitPaise = effectiveLimitPaise,
            hideBalances = hideBalances,
        )
    val previewTitle = stringResource(R.string.passbook_budget_rollover_preview_title)
    val startMonthText =
        startMonthLabel
            ?.takeIf { it.isNotBlank() }
            ?.let { stringResource(R.string.passbook_budget_rollover_preview_starts_month, it) }
    val spokenSummary =
        listOfNotNull(
            previewTitle,
            copy.spokenText,
            startMonthText,
        ).joinToString(". ")
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookBudgetTestTags.BUDGET_ROLLOVER_PREVIEW)
                .clearAndSetSemantics {
                    contentDescription = spokenSummary
                    liveRegion = LiveRegionMode.Polite
                },
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = previewTitle,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = copy.visualText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (startMonthText != null) {
                Text(
                    text = startMonthText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PassbookBudgetScopeNote(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

@Composable
private fun PassbookBudgetEditorScopeNotice(
    accountLabel: String,
    onClearAccountFilter: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookBudgetTestTags.BUDGET_EDITOR_SCOPE_NOTICE),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier =
                        Modifier
                            .padding(top = 2.dp)
                            .size(18.dp),
                )
                Text(
                    text = stringResource(R.string.passbook_budget_editor_global_scope_notice, accountLabel),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.weight(1f),
                )
            }
            if (onClearAccountFilter != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = onClearAccountFilter,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(PassbookBudgetTestTags.BUDGET_EDITOR_CLEAR_FILTER_BUTTON),
                    ) {
                        Text(
                            text = stringResource(R.string.passbook_budget_editor_show_all_accounts_cta),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun budgetProgressIndicatorColor(level: BudgetAlertLevel): Color =
    when (level) {
        BudgetAlertLevel.NORMAL -> MaterialTheme.colorScheme.primary
        BudgetAlertLevel.WARNING_80 -> MaterialTheme.colorScheme.tertiary
        BudgetAlertLevel.EXCEEDED_100 -> MaterialTheme.colorScheme.error
    }

@Composable
private fun PassbookLeftToBudgetStrip(
    monthlyIncomePaise: Long,
    totalCategoryBudgetedPaise: Long,
    leftToBudgetPaise: Long,
    isOverAllocated: Boolean,
    hideBalances: Boolean,
    modifier: Modifier = Modifier,
) {
    if (monthlyIncomePaise <= 0L) {
        PassbookLeftToBudgetNoIncomeStrip(
            totalCategoryBudgetedPaise = totalCategoryBudgetedPaise,
            hideBalances = hideBalances,
            modifier = modifier,
        )
        return
    }

    val effectiveOverAllocated = isOverAllocated && leftToBudgetPaise < 0L
    val incomeDisplay = passbookMaskedAmountDisplay(monthlyIncomePaise, hideBalances)
    val allocatedDisplay = passbookMaskedAmountDisplay(totalCategoryBudgetedPaise, hideBalances)
    val remainingDisplay = passbookMaskedAmountDisplay(abs(leftToBudgetPaise), hideBalances)
    val stripCd =
        stringResource(
            if (effectiveOverAllocated) {
                R.string.passbook_budget_left_to_budget_over_cd
            } else {
                R.string.passbook_budget_left_to_budget_cd
            },
            incomeDisplay.spokenText,
            allocatedDisplay.spokenText,
            remainingDisplay.spokenText,
        )
    val remainingValueColor =
        passbookPrivacyStatusColor(
            hideBalances = hideBalances,
            visibleColor =
                if (effectiveOverAllocated) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                },
        )
    val borderColor =
        if (effectiveOverAllocated && !hideBalances) {
            MaterialTheme.colorScheme.error
        } else {
            LocalPrivateSmsExtendedColors.current.controlBorder
        }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, borderColor),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookBudgetTestTags.LEFT_TO_BUDGET_STRIP),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .passbookMaskedContainerSemantics(contentDescription = stripCd),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LeftToBudgetMetricColumn(
                    label = stringResource(R.string.passbook_budget_left_to_budget_income_label),
                    value = incomeDisplay.visualText,
                    valueColor = MaterialTheme.colorScheme.onSurface,
                )
                LeftToBudgetMetricColumn(
                    label = stringResource(R.string.passbook_budget_left_to_budget_allocated_label),
                    value = allocatedDisplay.visualText,
                    valueColor = MaterialTheme.colorScheme.onSurface,
                )
                LeftToBudgetMetricColumn(
                    label =
                        stringResource(
                            if (effectiveOverAllocated) {
                                R.string.passbook_budget_left_to_budget_over_allocated_label
                            } else {
                                R.string.passbook_budget_left_to_budget_remaining_label
                            },
                        ),
                    value = remainingDisplay.visualText,
                    valueColor = remainingValueColor,
                )
            }

            if (effectiveOverAllocated) {
                PassbookLeftToBudgetOverAllocatedBadge(
                    remainingVisualText = remainingDisplay.visualText,
                    remainingSpokenText = remainingDisplay.spokenText,
                    hideBalances = hideBalances,
                )
            }
        }
    }
}

@Composable
private fun PassbookLeftToBudgetNoIncomeStrip(
    totalCategoryBudgetedPaise: Long,
    hideBalances: Boolean,
    modifier: Modifier = Modifier,
) {
    val allocatedDisplay =
        if (totalCategoryBudgetedPaise > 0L) {
            passbookMaskedAmountDisplay(totalCategoryBudgetedPaise, hideBalances)
        } else {
            null
        }
    val visualText =
        if (allocatedDisplay != null) {
            stringResource(R.string.passbook_budget_left_to_budget_no_income_allocated, allocatedDisplay.visualText)
        } else {
            stringResource(R.string.passbook_budget_left_to_budget_no_income)
        }
    val spokenText =
        if (allocatedDisplay != null) {
            stringResource(R.string.passbook_budget_left_to_budget_no_income_allocated_cd, allocatedDisplay.spokenText)
        } else {
            stringResource(R.string.passbook_budget_left_to_budget_no_income_cd)
        }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookBudgetTestTags.LEFT_TO_BUDGET_NO_INCOME)
                .passbookMaskedContainerSemantics(contentDescription = spokenText),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = visualText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PassbookLeftToBudgetOverAllocatedBadge(
    remainingVisualText: String,
    remainingSpokenText: String,
    hideBalances: Boolean,
) {
    val badgeBg =
        passbookPrivacyStatusColor(
            hideBalances = hideBalances,
            visibleColor = MaterialTheme.colorScheme.errorContainer,
            maskedColor = MaterialTheme.colorScheme.surfaceVariant,
        )
    val badgeFg =
        passbookPrivacyStatusColor(
            hideBalances = hideBalances,
            visibleColor = MaterialTheme.colorScheme.onErrorContainer,
            maskedColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    val badgeVisualText =
        if (hideBalances) {
            stringResource(R.string.passbook_budget_left_to_budget_over_allocated_masked_badge)
        } else {
            stringResource(
                R.string.passbook_budget_left_to_budget_over_allocated_badge,
                remainingVisualText,
            )
        }
    val badgeSpokenText =
        if (hideBalances) {
            stringResource(R.string.passbook_budget_left_to_budget_over_allocated_masked_cd)
        } else {
            stringResource(
                R.string.passbook_budget_left_to_budget_over_allocated_cd,
                remainingSpokenText,
            )
        }
    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = badgeBg,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookBudgetTestTags.LEFT_TO_BUDGET_OVER_ALLOCATED_BADGE)
                .clearAndSetSemantics {
                    contentDescription = badgeSpokenText
                    liveRegion = LiveRegionMode.Polite
                },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = if (hideBalances) Icons.Outlined.Info else Icons.Outlined.WarningAmber,
                contentDescription = null,
                tint = badgeFg,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = badgeVisualText,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = badgeFg,
            )
        }
    }
}

@Composable
private fun LeftToBudgetMetricColumn(
    label: String,
    value: String,
    valueColor: Color,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = valueColor,
        )
    }
}

@Composable
private fun passbookBudgetAutoFillStatusMessage(
    appliedPaise: Long?,
    hideBalances: Boolean,
): String {
    val paise = appliedPaise ?: return ""
    return if (hideBalances) {
        stringResource(R.string.passbook_budget_autofill_applied_masked_status)
    } else {
        val spokenAmount = passbookMaskedAmountDisplay(paise, hideBalances = false).spokenText
        stringResource(R.string.passbook_budget_autofill_applied_status, spokenAmount)
    }
}

@Composable
private fun PassbookBudgetAutoFillRow(
    suggestions: BudgetAutoFillSuggestions,
    hideBalances: Boolean,
    onApplyPaise: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookBudgetTestTags.BUDGET_AUTOFILL_ROW),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SectionHeader(
            title = stringResource(R.string.passbook_budget_autofill_section_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            suggestions.lastMonthSpendPaise?.let { lastMonthPaise ->
                val display = passbookMaskedAmountDisplay(lastMonthPaise, hideBalances)
                val chipVisualLabel = stringResource(R.string.passbook_budget_autofill_last_month, display.visualText)
                val chipSpokenLabel = stringResource(R.string.passbook_budget_autofill_last_month_cd, display.spokenText)
                PrivateSmsActionChip(
                    onClick = { onApplyPaise(lastMonthPaise) },
                    label = { Text(text = chipVisualLabel, style = MaterialTheme.typography.labelMedium) },
                    modifier =
                        Modifier
                            .semantics { contentDescription = chipSpokenLabel }
                            .testTag(PassbookBudgetTestTags.BUDGET_AUTOFILL_LAST_MONTH_CHIP),
                )
            }
            suggestions.threeMonthAverageSpendPaise?.let { avgPaise ->
                val display = passbookMaskedAmountDisplay(avgPaise, hideBalances)
                val chipVisualLabel = stringResource(R.string.passbook_budget_autofill_three_month_avg, display.visualText)
                val chipSpokenLabel =
                    stringResource(R.string.passbook_budget_autofill_three_month_avg_cd, display.spokenText)
                PrivateSmsActionChip(
                    onClick = { onApplyPaise(avgPaise) },
                    label = { Text(text = chipVisualLabel, style = MaterialTheme.typography.labelMedium) },
                    modifier =
                        Modifier
                            .semantics { contentDescription = chipSpokenLabel }
                            .testTag(PassbookBudgetTestTags.BUDGET_AUTOFILL_THREE_MONTH_AVG_CHIP),
                )
            }
        }
    }
}

@Composable
private fun PassbookBudgetWarningThresholdSelector(
    selectedThresholdPercent: Int,
    onSelectThresholdPercent: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SectionHeader(
            title = stringResource(R.string.passbook_budget_warning_threshold_section_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PrivateSmsSingleSelectChipGroup(
            layout = SingleSelectChipLayout.FlowWrap,
            horizontalSpacing = 8.dp,
            verticalSpacing = 6.dp,
        ) {
            PassbookBudgetCalculator.PRESET_WARNING_THRESHOLD_PERCENTS.forEach { percent ->
                val chipLabel =
                    if (percent == PassbookBudgetCalculator.DEFAULT_WARNING_THRESHOLD_PERCENT) {
                        stringResource(R.string.passbook_budget_warning_threshold_chip_default, percent)
                    } else {
                        stringResource(R.string.passbook_budget_warning_threshold_chip, percent)
                    }
                RadioChip(
                    selected = selectedThresholdPercent == percent,
                    onClick = { onSelectThresholdPercent(percent) },
                    label = { Text(chipLabel) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookBudgetTestTags.warningThresholdChip(percent)),
                )
            }
        }
        Text(
            text = stringResource(R.string.passbook_budget_warning_threshold_desc, selectedThresholdPercent),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
