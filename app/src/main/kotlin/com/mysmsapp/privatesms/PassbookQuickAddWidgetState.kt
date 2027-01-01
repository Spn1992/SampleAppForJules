package com.mysmsapp.privatesms

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.feature.finance.CashWalletCycleRefreshSignature
import com.mysmsapp.privatesms.feature.finance.CashWalletCycleSpendCalculator
import com.mysmsapp.privatesms.feature.finance.CashWalletManualExpenseSignature
import com.mysmsapp.privatesms.feature.finance.MANUAL_CASH_ACCOUNT_ID
import com.mysmsapp.privatesms.feature.finance.ManualCashExpense
import com.mysmsapp.privatesms.feature.finance.OfflineFxRate
import com.mysmsapp.privatesms.feature.finance.PassbookCategoryKey
import com.mysmsapp.privatesms.feature.finance.PassbookCustomCategoryStore
import com.mysmsapp.privatesms.feature.finance.PassbookDuplicateMergeLink
import com.mysmsapp.privatesms.feature.finance.PassbookLocalMetadataStore
import com.mysmsapp.privatesms.feature.finance.PassbookMerchantPatternRule
import com.mysmsapp.privatesms.feature.finance.PassbookMerchantRuleActions
import com.mysmsapp.privatesms.feature.finance.RefundLink
import com.mysmsapp.privatesms.feature.finance.TransactionAnnotation
import com.mysmsapp.privatesms.feature.finance.projectCashWalletCycleRefreshSignature
import com.mysmsapp.privatesms.feature.finance.projectCashWalletManualExpenseSignature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOf
import java.time.ZoneId

private const val PASSBOOK_WIDGET_OPEN_PASSBOOK_REQUEST_CODE = 7500
private const val PASSBOOK_WIDGET_ADD_CASH_REQUEST_CODE = 7501

internal sealed interface PassbookQuickAddWidgetState {
    data object Locked : PassbookQuickAddWidgetState

    data object PreviewsHidden : PassbookQuickAddWidgetState

    data object BalancesHidden : PassbookQuickAddWidgetState

    data object CashWalletHidden : PassbookQuickAddWidgetState

    data object LoadError : PassbookQuickAddWidgetState

    data object Empty : PassbookQuickAddWidgetState

    data class Content(
        val monthCashSpendPaise: Long,
        val monthCashEntryCount: Int,
        val unconvertedForeignEntryCount: Int = 0,
    ) : PassbookQuickAddWidgetState
}

@Suppress("LongParameterList")
internal data class PassbookQuickAddWidgetDependencies(
    val vaultAuthSessionManager: VaultAuthSessionManager,
    val financeAuthSessionManager: FinanceAuthSessionManager,
    val passbookPrivacyPreferencesStore: PassbookPrivacyPreferencesStore? = null,
    val previewPreferencesStore: NotificationPreviewPreferencesStore? = null,
    val passbookLocalMetadataStore: PassbookLocalMetadataStore? = null,
    val passbookCustomCategoryStore: PassbookCustomCategoryStore? = null,
    val hideBalancesOverride: (suspend () -> Boolean)? = null,
    val nowEpochMs: Long = System.currentTimeMillis(),
    val zoneId: ZoneId = ZoneId.systemDefault(),
)

private data class PassbookWidgetMetadataSnapshot(
    val manualExpenses: List<ManualCashExpense>,
    val annotations: Map<String, TransactionAnnotation>,
    val offlineFxRates: Map<String, OfflineFxRate>,
    val financialMonthStartDay: Int,
    val mergedDuplicateLinks: List<PassbookDuplicateMergeLink>,
    val refundLinks: List<RefundLink>,
    val merchantCategoryRules: Map<String, PassbookCategoryKey>,
    val merchantPatternRules: List<PassbookMerchantPatternRule>,
    val exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions>,
    val hiddenAccountIds: Set<String> = emptySet(),
)

internal suspend fun loadPassbookQuickAddWidgetState(
    isUserUnlocked: Boolean,
    dependencies: PassbookQuickAddWidgetDependencies,
): PassbookQuickAddWidgetState {
    if (!isUserUnlocked) return PassbookQuickAddWidgetState.Locked

    val vaultAuth = dependencies.vaultAuthSessionManager
    val financeAuth = dependencies.financeAuthSessionManager
    vaultAuth.awaitHydration()
    financeAuth.awaitHydration()

    if (shouldRedactFinanceWidget(vaultAuth, financeAuth)) {
        return PassbookQuickAddWidgetState.Locked
    }

    val previewPrivacyMode =
        resolvePassbookQuickAddPreviewPrivacyMode(dependencies.previewPreferencesStore)
            ?: return PassbookQuickAddWidgetState.LoadError
    if (previewPrivacyMode.redactsNonMessageAlertDetails) {
        return PassbookQuickAddWidgetState.PreviewsHidden
    }

    val hideBalances =
        resolveFinanceWidgetHideBalancesPreference(
            store = dependencies.passbookPrivacyPreferencesStore,
            override = dependencies.hideBalancesOverride,
        ) ?: return PassbookQuickAddWidgetState.LoadError
    if (hideBalances) {
        return PassbookQuickAddWidgetState.BalancesHidden
    }

    val metadataStore = dependencies.passbookLocalMetadataStore ?: return PassbookQuickAddWidgetState.Empty
    val snapshot =
        snapshotPassbookWidgetMetadata(
            metadataStore = metadataStore,
            customCategoryStore = dependencies.passbookCustomCategoryStore,
        ) ?: return PassbookQuickAddWidgetState.LoadError

    return buildPassbookQuickAddContentState(
        manualCashExpenses = snapshot.manualExpenses,
        nowEpochMs = dependencies.nowEpochMs,
        zoneId = dependencies.zoneId,
        annotations = snapshot.annotations,
        offlineFxRates = snapshot.offlineFxRates,
        financialMonthStartDay = snapshot.financialMonthStartDay,
        mergedDuplicateLinks = snapshot.mergedDuplicateLinks,
        refundLinks = snapshot.refundLinks,
        merchantCategoryRules = snapshot.merchantCategoryRules,
        merchantPatternRules = snapshot.merchantPatternRules,
        exactMerchantRuleActions = snapshot.exactMerchantRuleActions,
        hiddenAccountIds = snapshot.hiddenAccountIds,
    )
}

private suspend fun snapshotPassbookWidgetMetadata(
    metadataStore: PassbookLocalMetadataStore,
    customCategoryStore: PassbookCustomCategoryStore?,
): PassbookWidgetMetadataSnapshot? =
    runCatching {
        metadataStore.awaitHydration()
        customCategoryStore?.awaitHydration()
        PassbookWidgetMetadataSnapshot(
            manualExpenses = metadataStore.manualCashExpenses.value,
            annotations = metadataStore.annotations.value,
            offlineFxRates = metadataStore.offlineFxRates.value,
            financialMonthStartDay = metadataStore.financialMonthStartDay.value,
            mergedDuplicateLinks = metadataStore.mergedDuplicateLinks.value,
            refundLinks = metadataStore.refundLinks.value,
            merchantCategoryRules = customCategoryStore?.merchantRules?.value.orEmpty(),
            merchantPatternRules = customCategoryStore?.merchantPatternRules?.value.orEmpty(),
            exactMerchantRuleActions = customCategoryStore?.exactMerchantRuleActions?.value.orEmpty(),
            hiddenAccountIds = metadataStore.hiddenAccountIds.value,
        )
    }.getOrElse { throwable ->
        if (throwable is CancellationException) throw throwable
        null
    }

private suspend fun resolvePassbookQuickAddPreviewPrivacyMode(
    previewPreferencesStore: NotificationPreviewPreferencesStore?,
): NotificationPreviewPrivacyMode? {
    val store = previewPreferencesStore ?: return NotificationPreviewPrivacyMode.DEFAULT
    return runCatching {
        store.getMode()
    }.getOrElse { throwable ->
        if (throwable is CancellationException) throw throwable
        null
    }
}

@Suppress("LongParameterList")
internal fun buildPassbookQuickAddContentState(
    manualCashExpenses: List<ManualCashExpense>,
    nowEpochMs: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
    annotations: Map<String, TransactionAnnotation> = emptyMap(),
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    mergedDuplicateLinks: List<PassbookDuplicateMergeLink> = emptyList(),
    refundLinks: List<RefundLink> = emptyList(),
    merchantCategoryRules: Map<String, PassbookCategoryKey> = emptyMap(),
    merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
    exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
    hiddenAccountIds: Set<String> = emptySet(),
): PassbookQuickAddWidgetState {
    if (MANUAL_CASH_ACCOUNT_ID in hiddenAccountIds) return PassbookQuickAddWidgetState.CashWalletHidden
    if (manualCashExpenses.isEmpty()) return PassbookQuickAddWidgetState.Empty
    val summary =
        CashWalletCycleSpendCalculator.calculate(
            manualCashExpenses = manualCashExpenses,
            targetEpochMillis = nowEpochMs,
            zoneId = zoneId,
            annotations = annotations,
            offlineFxRates = offlineFxRates,
            financialMonthStartDay = financialMonthStartDay,
            mergedDuplicateLinks = mergedDuplicateLinks,
            refundLinks = refundLinks,
            merchantCategoryRules = merchantCategoryRules,
            merchantPatternRules = merchantPatternRules,
            exactMerchantRuleActions = exactMerchantRuleActions,
        )
    if (summary.qualifyingEntryCount == 0 && summary.unconvertedForeignEntryCount == 0) {
        return PassbookQuickAddWidgetState.Empty
    }
    return PassbookQuickAddWidgetState.Content(
        monthCashSpendPaise = summary.totalSpendInrPaise,
        monthCashEntryCount = summary.qualifyingEntryCount,
        unconvertedForeignEntryCount = summary.unconvertedForeignEntryCount,
    )
}

internal object PassbookQuickAddWidgetRenderer {
    fun buildRemoteViews(
        context: Context,
        state: PassbookQuickAddWidgetState,
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_passbook_quick_add)
        val openPassbookPendingIntent = buildOpenPassbookPendingIntent(context)
        val addCashPendingIntent = buildAddCashPendingIntent(context)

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
                bindRedactedState(
                    context = context,
                    views = views,
                    titleResId = R.string.widget_passbook_locked_title,
                    subtitleResId = R.string.widget_passbook_locked_subtitle,
                )
            PassbookQuickAddWidgetState.PreviewsHidden ->
                bindRedactedState(
                    context = context,
                    views = views,
                    titleResId = R.string.widget_passbook_previews_hidden_title,
                    subtitleResId = R.string.widget_passbook_previews_hidden_subtitle,
                )
            PassbookQuickAddWidgetState.BalancesHidden ->
                bindRedactedState(
                    context = context,
                    views = views,
                    titleResId = R.string.widget_passbook_balances_hidden_title,
                    subtitleResId = R.string.widget_passbook_balances_hidden_subtitle,
                )
            PassbookQuickAddWidgetState.CashWalletHidden ->
                bindRedactedState(
                    context = context,
                    views = views,
                    titleResId = R.string.widget_passbook_cash_wallet_hidden_title,
                    subtitleResId = R.string.widget_passbook_cash_wallet_hidden_subtitle,
                )
            PassbookQuickAddWidgetState.LoadError ->
                bindRedactedState(
                    context = context,
                    views = views,
                    titleResId = R.string.widget_passbook_load_error_title,
                    subtitleResId = R.string.widget_passbook_load_error_subtitle,
                )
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

        val formattedAmount = InrCurrencyFormatter.formatRupeesFromPaise(state.monthCashSpendPaise)
        views.setTextViewText(R.id.widget_passbook_spend_amount, formattedAmount)
        views.setContentDescription(
            R.id.widget_passbook_spend_amount,
            context.getString(R.string.widget_passbook_month_cash_spend_cd, formattedAmount),
        )
        val entryCountText = formatPassbookWidgetEntryCountSubtitle(context, state)
        views.setTextViewText(R.id.widget_passbook_entry_count, entryCountText)
    }

    private fun formatPassbookWidgetEntryCountSubtitle(
        context: Context,
        state: PassbookQuickAddWidgetState.Content,
    ): String {
        val unconvertedCount = state.unconvertedForeignEntryCount
        if (unconvertedCount <= 0) {
            return context.resources.getQuantityString(
                R.plurals.widget_passbook_cash_entries_count,
                state.monthCashEntryCount,
                state.monthCashEntryCount,
            )
        }
        if (state.monthCashEntryCount <= 0) {
            return context.resources.getQuantityString(
                R.plurals.widget_passbook_unconverted_foreign_entries_only,
                unconvertedCount,
                unconvertedCount,
            )
        }
        val baseCountText =
            context.resources.getQuantityString(
                R.plurals.widget_passbook_cash_entries_count,
                state.monthCashEntryCount,
                state.monthCashEntryCount,
            )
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

    private fun buildOpenPassbookPendingIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            PASSBOOK_WIDGET_OPEN_PASSBOOK_REQUEST_CODE,
            buildOpenPassbookIntent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun buildAddCashPendingIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            PASSBOOK_WIDGET_ADD_CASH_REQUEST_CODE,
            buildAddCashIntent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
}

internal typealias WidgetManualCashSignature = CashWalletManualExpenseSignature

internal typealias WidgetPassbookQuickAddRefreshSignature = CashWalletCycleRefreshSignature

internal fun projectWidgetManualCashSignature(expenses: List<ManualCashExpense>): List<WidgetManualCashSignature> =
    projectCashWalletManualExpenseSignature(expenses)

@Suppress("LongParameterList")
internal fun projectWidgetPassbookQuickAddRefreshSignature(
    expenses: List<ManualCashExpense>,
    annotations: Map<String, TransactionAnnotation>,
    offlineFxRates: Map<String, OfflineFxRate>,
    financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    mergedDuplicateLinks: List<PassbookDuplicateMergeLink> = emptyList(),
    refundLinks: List<RefundLink> = emptyList(),
    merchantCategoryRules: Map<String, PassbookCategoryKey> = emptyMap(),
    merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
    exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
    hiddenAccountIds: Set<String> = emptySet(),
): WidgetPassbookQuickAddRefreshSignature =
    projectCashWalletCycleRefreshSignature(
        expenses = expenses,
        annotations = annotations,
        offlineFxRates = offlineFxRates,
        financialMonthStartDay = financialMonthStartDay,
        mergedDuplicateLinks = mergedDuplicateLinks,
        refundLinks = refundLinks,
        merchantCategoryRules = merchantCategoryRules,
        merchantPatternRules = merchantPatternRules,
        exactMerchantRuleActions = exactMerchantRuleActions,
        hiddenAccountIds = hiddenAccountIds,
    )

private data class WidgetLocalRefreshInputs(
    val expenses: List<ManualCashExpense>,
    val annotations: Map<String, TransactionAnnotation>,
    val offlineFxRates: Map<String, OfflineFxRate>,
    val financialMonthStartDay: Int,
    val mergedDuplicateLinks: List<PassbookDuplicateMergeLink>,
)

private data class WidgetRuleAndRefundRefreshInputs(
    val refundLinks: List<RefundLink>,
    val merchantCategoryRules: Map<String, PassbookCategoryKey>,
    val merchantPatternRules: List<PassbookMerchantPatternRule>,
    val exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions>,
)

@OptIn(FlowPreview::class)
@Suppress("LongParameterList")
internal suspend fun collectPassbookQuickAddWidgetRefreshes(
    manualCashExpensesFlow: Flow<List<ManualCashExpense>>,
    annotationsFlow: Flow<Map<String, TransactionAnnotation>> = flowOf(emptyMap()),
    offlineFxRatesFlow: Flow<Map<String, OfflineFxRate>> = flowOf(emptyMap()),
    debounceMs: Long = WIDGET_THREADS_DEBOUNCE_MS,
    financialMonthStartDayFlow: Flow<Int> = flowOf(SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY),
    mergedDuplicateLinksFlow: Flow<List<PassbookDuplicateMergeLink>> = flowOf(emptyList()),
    refundLinksFlow: Flow<List<RefundLink>> = flowOf(emptyList()),
    merchantCategoryRulesFlow: Flow<Map<String, PassbookCategoryKey>> = flowOf(emptyMap()),
    merchantPatternRulesFlow: Flow<List<PassbookMerchantPatternRule>> = flowOf(emptyList()),
    exactMerchantRuleActionsFlow: Flow<Map<String, PassbookMerchantRuleActions>> = flowOf(emptyMap()),
    hiddenAccountIdsFlow: Flow<Set<String>> = flowOf(emptySet()),
    onRefresh: () -> Unit,
) {
    val localFlow =
        combine(
            manualCashExpensesFlow,
            annotationsFlow,
            offlineFxRatesFlow,
            financialMonthStartDayFlow,
            mergedDuplicateLinksFlow,
            ::WidgetLocalRefreshInputs,
        )
    val rulesAndRefundsFlow =
        combine(
            refundLinksFlow,
            merchantCategoryRulesFlow,
            merchantPatternRulesFlow,
            exactMerchantRuleActionsFlow,
            ::WidgetRuleAndRefundRefreshInputs,
        )
    combine(localFlow, rulesAndRefundsFlow, hiddenAccountIdsFlow) { local, rulesAndRefunds, hiddenAccountIds ->
        projectCashWalletCycleRefreshSignature(
            expenses = local.expenses,
            annotations = local.annotations,
            offlineFxRates = local.offlineFxRates,
            financialMonthStartDay = local.financialMonthStartDay,
            mergedDuplicateLinks = local.mergedDuplicateLinks,
            refundLinks = rulesAndRefunds.refundLinks,
            merchantCategoryRules = rulesAndRefunds.merchantCategoryRules,
            merchantPatternRules = rulesAndRefunds.merchantPatternRules,
            exactMerchantRuleActions = rulesAndRefunds.exactMerchantRuleActions,
            hiddenAccountIds = hiddenAccountIds,
        )
    }.distinctUntilChanged()
        .drop(1)
        .debounce(debounceMs)
        .collect {
            onRefresh()
        }
}
