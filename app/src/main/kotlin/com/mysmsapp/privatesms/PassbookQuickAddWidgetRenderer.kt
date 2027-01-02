package com.mysmsapp.privatesms

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.feature.finance.BudgetAlertLevel

private const val PASSBOOK_WIDGET_OPEN_PASSBOOK_REQUEST_CODE = 7500
private const val PASSBOOK_WIDGET_ADD_CASH_REQUEST_CODE = 7501
private const val PASSBOOK_WIDGET_PROGRESS_MAX = 100

private data class PassbookWidgetBudgetPresentation(
    val activeBarId: Int,
    val statusText: String,
    val statusContentDescription: String,
    val statusColorRes: Int,
)

internal object PassbookQuickAddWidgetRenderer {
    private val BUDGET_PROGRESS_BAR_IDS =
        intArrayOf(
            R.id.widget_passbook_budget_progress_normal,
            R.id.widget_passbook_budget_progress_warning,
            R.id.widget_passbook_budget_progress_exceeded,
        )

    fun buildRemoteViews(
        context: Context,
        state: PassbookQuickAddWidgetState,
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_passbook_quick_add)
        val openPassbookPendingIntent =
            buildActivityPendingIntent(
                context = context,
                requestCode = PASSBOOK_WIDGET_OPEN_PASSBOOK_REQUEST_CODE,
                intent = buildOpenPassbookIntent(context),
            )
        val addCashPendingIntent =
            buildActivityPendingIntent(
                context = context,
                requestCode = PASSBOOK_WIDGET_ADD_CASH_REQUEST_CODE,
                intent = buildAddCashIntent(context),
            )

        views.setOnClickPendingIntent(R.id.widget_passbook_root, openPassbookPendingIntent)
        views.setOnClickPendingIntent(R.id.widget_passbook_header, openPassbookPendingIntent)
        views.setOnClickPendingIntent(R.id.widget_passbook_title, openPassbookPendingIntent)
        views.setOnClickPendingIntent(R.id.widget_passbook_add_cash_button, addCashPendingIntent)
        views.setOnClickPendingIntent(R.id.widget_passbook_redacted_container, openPassbookPendingIntent)
        views.setOnClickPendingIntent(R.id.widget_passbook_empty_container, openPassbookPendingIntent)
        views.setOnClickPendingIntent(R.id.widget_passbook_content_container, openPassbookPendingIntent)

        clearContentSlots(views)
        when (state) {
            PassbookQuickAddWidgetState.Locked ->
                bindRedactedState(context, views, R.string.widget_passbook_locked_title, R.string.widget_passbook_locked_subtitle)
            PassbookQuickAddWidgetState.PreviewsHidden ->
                bindRedactedState(
                    context,
                    views,
                    R.string.widget_passbook_previews_hidden_title,
                    R.string.widget_passbook_previews_hidden_subtitle,
                )
            PassbookQuickAddWidgetState.BalancesHidden ->
                bindRedactedState(
                    context,
                    views,
                    R.string.widget_passbook_balances_hidden_title,
                    R.string.widget_passbook_balances_hidden_subtitle,
                )
            PassbookQuickAddWidgetState.AllAccountsHidden ->
                bindRedactedState(
                    context,
                    views,
                    R.string.widget_passbook_all_accounts_hidden_title,
                    R.string.widget_passbook_all_accounts_hidden_subtitle,
                )
            PassbookQuickAddWidgetState.LoadError ->
                bindRedactedState(context, views, R.string.widget_passbook_load_error_title, R.string.widget_passbook_load_error_subtitle)
            PassbookQuickAddWidgetState.Empty -> bindEmptyState(views)
            is PassbookQuickAddWidgetState.Content -> bindContentState(context, views, state)
        }
        return views
    }

    private fun clearContentSlots(views: RemoteViews) {
        views.setTextViewText(R.id.widget_passbook_redacted_title, "")
        views.setTextViewText(R.id.widget_passbook_redacted_subtitle, "")
        views.setTextViewText(R.id.widget_passbook_spend_amount, "")
        views.setContentDescription(R.id.widget_passbook_spend_amount, null)
        views.setTextViewText(R.id.widget_passbook_entry_count, "")
        views.setContentDescription(R.id.widget_passbook_entry_count, null)
        views.setViewVisibility(R.id.widget_passbook_entry_count, View.GONE)
        views.setTextViewText(R.id.widget_passbook_budget_status, "")
        views.setContentDescription(R.id.widget_passbook_budget_status, null)
        views.setViewVisibility(R.id.widget_passbook_budget_status, View.GONE)
        for (barId in BUDGET_PROGRESS_BAR_IDS) {
            views.setProgressBar(barId, PASSBOOK_WIDGET_PROGRESS_MAX, 0, false)
            views.setViewVisibility(barId, View.GONE)
            views.setContentDescription(barId, null)
        }
    }

    private fun bindRedactedState(
        context: Context,
        views: RemoteViews,
        titleResId: Int,
        subtitleResId: Int,
    ) {
        views.setViewVisibility(R.id.widget_passbook_redacted_container, View.VISIBLE)
        views.setViewVisibility(R.id.widget_passbook_empty_container, View.GONE)
        views.setViewVisibility(R.id.widget_passbook_content_container, View.GONE)
        views.setTextViewText(R.id.widget_passbook_redacted_title, context.getString(titleResId))
        views.setTextViewText(R.id.widget_passbook_redacted_subtitle, context.getString(subtitleResId))
    }

    private fun bindEmptyState(views: RemoteViews) {
        views.setViewVisibility(R.id.widget_passbook_redacted_container, View.GONE)
        views.setViewVisibility(R.id.widget_passbook_empty_container, View.VISIBLE)
        views.setViewVisibility(R.id.widget_passbook_content_container, View.GONE)
    }

    private fun bindContentState(
        context: Context,
        views: RemoteViews,
        state: PassbookQuickAddWidgetState.Content,
    ) {
        views.setViewVisibility(R.id.widget_passbook_redacted_container, View.GONE)
        views.setViewVisibility(R.id.widget_passbook_empty_container, View.GONE)
        views.setViewVisibility(R.id.widget_passbook_content_container, View.VISIBLE)

        val formattedAmount = InrCurrencyFormatter.formatRupeesFromPaise(state.totalSpendPaise)
        views.setTextViewText(R.id.widget_passbook_spend_amount, formattedAmount)
        views.setContentDescription(
            R.id.widget_passbook_spend_amount,
            context.getString(R.string.widget_passbook_month_spend_cd, formattedAmount),
        )

        val budget = state.budgetStatus
        if (budget != null) {
            bindBudgetProgress(context, views, budget)
        } else {
            views.setViewVisibility(R.id.widget_passbook_entry_count, View.VISIBLE)
            views.setTextViewText(
                R.id.widget_passbook_entry_count,
                formatPassbookWidgetEntryCountSubtitle(context, state),
            )
        }
    }

    private fun bindBudgetProgress(
        context: Context,
        views: RemoteViews,
        budget: PassbookWidgetBudgetStatus,
    ) {
        val presentation = resolveBudgetStatusPresentation(context, budget)
        val clampedProgress = budget.utilizationPercent.coerceIn(0, PASSBOOK_WIDGET_PROGRESS_MAX)
        views.setViewVisibility(presentation.activeBarId, View.VISIBLE)
        views.setProgressBar(presentation.activeBarId, PASSBOOK_WIDGET_PROGRESS_MAX, clampedProgress, false)
        views.setViewVisibility(R.id.widget_passbook_budget_status, View.VISIBLE)
        views.setTextViewText(R.id.widget_passbook_budget_status, presentation.statusText)
        views.setTextColor(
            R.id.widget_passbook_budget_status,
            ContextCompat.getColor(context, presentation.statusColorRes),
        )
        views.setContentDescription(R.id.widget_passbook_budget_status, presentation.statusContentDescription)
    }

    internal fun buildOpenPassbookIntent(context: Context): Intent =
        Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(
                NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION,
                NotificationActionContract.DESTINATION_PASSBOOK,
            )
        }

    internal fun buildAddCashIntent(context: Context): Intent =
        Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(
                NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION,
                NotificationActionContract.DESTINATION_PASSBOOK_ADD_CASH,
            )
        }

    private fun buildActivityPendingIntent(
        context: Context,
        requestCode: Int,
        intent: Intent,
    ): PendingIntent =
        PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
}

private fun resolveBudgetStatusPresentation(
    context: Context,
    budget: PassbookWidgetBudgetStatus,
): PassbookWidgetBudgetPresentation {
    val limitText = InrCurrencyFormatter.formatRupeesFromPaise(budget.effectiveLimitPaise)
    val percent = budget.utilizationPercent
    if (budget.alertLevel == BudgetAlertLevel.EXCEEDED_100) {
        val overspentText = InrCurrencyFormatter.formatRupeesFromPaise(budget.overspentPaise)
        return PassbookWidgetBudgetPresentation(
            activeBarId = R.id.widget_passbook_budget_progress_exceeded,
            statusText = context.getString(R.string.widget_passbook_budget_exceeded, percent, limitText, overspentText),
            statusContentDescription =
                context.getString(R.string.widget_passbook_budget_exceeded_cd, percent, limitText, overspentText),
            statusColorRes = R.color.widget_overdue_text,
        )
    }
    val remainingText = InrCurrencyFormatter.formatRupeesFromPaise(budget.remainingPaise)
    val isWarning = budget.alertLevel == BudgetAlertLevel.WARNING_80
    val cdRes = if (isWarning) R.string.widget_passbook_budget_warning_cd else R.string.widget_passbook_budget_normal_cd
    return PassbookWidgetBudgetPresentation(
        activeBarId =
            if (isWarning) R.id.widget_passbook_budget_progress_warning else R.id.widget_passbook_budget_progress_normal,
        statusText = context.getString(R.string.widget_passbook_budget_remaining, percent, limitText, remainingText),
        statusContentDescription = context.getString(cdRes, percent, limitText, remainingText),
        statusColorRes = if (isWarning) R.color.widget_warning_text else R.color.widget_secondary_text,
    )
}

private fun formatPassbookWidgetEntryCountSubtitle(
    context: Context,
    state: PassbookQuickAddWidgetState.Content,
): String {
    val unconvertedCount = state.unconvertedForeignEntryCount
    val smsCount = state.smsEntryCount
    val cashCount = state.monthCashEntryCount
    val baseCountText =
        when {
            smsCount > 0 && cashCount > 0 ->
                context.getString(
                    R.string.widget_passbook_mixed_entries_count,
                    smsCount,
                    cashCount,
                )
            smsCount > 0 ->
                context.resources.getQuantityString(
                    R.plurals.widget_passbook_sms_entries_count,
                    smsCount,
                    smsCount,
                )
            cashCount > 0 ->
                context.resources.getQuantityString(
                    R.plurals.widget_passbook_cash_entries_count,
                    cashCount,
                    cashCount,
                )
            else -> null
        }
    if (unconvertedCount <= 0) {
        return baseCountText.orEmpty()
    }
    if (baseCountText == null) {
        return context.resources.getQuantityString(
            R.plurals.widget_passbook_unconverted_foreign_entries_only,
            unconvertedCount,
            unconvertedCount,
        )
    }
    val unconvertedText =
        context.resources.getQuantityString(
            R.plurals.widget_passbook_unconverted_entries_short,
            unconvertedCount,
            unconvertedCount,
        )
    return context.getString(
        R.string.widget_passbook_entries_with_unconverted,
        baseCountText,
        unconvertedText,
    )
}
