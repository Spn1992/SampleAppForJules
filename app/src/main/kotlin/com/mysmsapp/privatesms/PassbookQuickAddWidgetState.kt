package com.mysmsapp.privatesms

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.feature.finance.MANUAL_CASH_ACCOUNT_ID
import com.mysmsapp.privatesms.feature.finance.ManualCashExpense
import com.mysmsapp.privatesms.feature.finance.OfflineFxRate
import com.mysmsapp.privatesms.feature.finance.PassbookLocalMetadataStore
import com.mysmsapp.privatesms.feature.finance.PassbookOfflineFxResolver
import com.mysmsapp.privatesms.feature.finance.TransactionAnnotation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

private const val PASSBOOK_WIDGET_OPEN_PASSBOOK_REQUEST_CODE = 7500
private const val PASSBOOK_WIDGET_ADD_CASH_REQUEST_CODE = 7501

internal sealed interface PassbookQuickAddWidgetState {
    data object Locked : PassbookQuickAddWidgetState

    data object PreviewsHidden : PassbookQuickAddWidgetState

    data object BalancesHidden : PassbookQuickAddWidgetState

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
    val hideBalancesOverride: (suspend () -> Boolean)? = null,
    val nowEpochMs: Long = System.currentTimeMillis(),
    val zoneId: ZoneId = ZoneId.systemDefault(),
)

private data class PassbookWidgetMetadataSnapshot(
    val manualExpenses: List<ManualCashExpense>,
    val annotations: Map<String, TransactionAnnotation>,
    val offlineFxRates: Map<String, OfflineFxRate>,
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

    if (shouldRedactPassbookQuickAddWidget(vaultAuth, financeAuth)) {
        return PassbookQuickAddWidgetState.Locked
    }

    val previewPrivacyMode =
        resolvePassbookQuickAddPreviewPrivacyMode(dependencies.previewPreferencesStore)
            ?: return PassbookQuickAddWidgetState.LoadError
    if (previewPrivacyMode.redactsNonMessageAlertDetails) {
        return PassbookQuickAddWidgetState.PreviewsHidden
    }

    val hideBalances =
        resolvePassbookQuickAddHideBalancesPreference(
            store = dependencies.passbookPrivacyPreferencesStore,
            override = dependencies.hideBalancesOverride,
        ) ?: return PassbookQuickAddWidgetState.LoadError
    if (hideBalances) {
        return PassbookQuickAddWidgetState.BalancesHidden
    }

    val metadataStore = dependencies.passbookLocalMetadataStore ?: return PassbookQuickAddWidgetState.Empty
    val snapshot =
        runCatching {
            metadataStore.awaitHydration()
            PassbookWidgetMetadataSnapshot(
                manualExpenses = metadataStore.manualCashExpenses.value,
                annotations = metadataStore.annotations.value,
                offlineFxRates = metadataStore.offlineFxRates.value,
            )
        }.getOrElse { throwable ->
            if (throwable is CancellationException) throw throwable
            return PassbookQuickAddWidgetState.LoadError
        }

    return buildPassbookQuickAddContentState(
        manualCashExpenses = snapshot.manualExpenses,
        nowEpochMs = dependencies.nowEpochMs,
        zoneId = dependencies.zoneId,
        annotations = snapshot.annotations,
        offlineFxRates = snapshot.offlineFxRates,
    )
}

private fun shouldRedactPassbookQuickAddWidget(
    vaultAuth: VaultAuthSessionManager,
    financeAuth: FinanceAuthSessionManager,
): Boolean {
    val vaultLockedOrError =
        !vaultAuth.isAuthStateHydrated.value ||
            vaultAuth.isAppLockEnabled.value ||
            vaultAuth.hasPinStorageReadError.value
    val financeLockedOrError =
        !financeAuth.isAuthStateHydrated.value ||
            financeAuth.isFinanceLockEnabled.value ||
            financeAuth.hasPinStorageReadError.value
    return vaultLockedOrError || financeLockedOrError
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

private suspend fun resolvePassbookQuickAddHideBalancesPreference(
    store: PassbookPrivacyPreferencesStore?,
    override: (suspend () -> Boolean)?,
): Boolean? {
    val loader: suspend () -> Boolean =
        when {
            override != null -> override
            store != null -> {
                { store.observeHideBalancesDefault().first() }
            }
            else -> return false
        }
    return runCatching {
        loader()
    }.getOrElse { throwable ->
        if (throwable is CancellationException) throw throwable
        null
    }
}

internal fun buildPassbookQuickAddContentState(
    manualCashExpenses: List<ManualCashExpense>,
    nowEpochMs: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
    annotations: Map<String, TransactionAnnotation> = emptyMap(),
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
): PassbookQuickAddWidgetState {
    if (manualCashExpenses.isEmpty()) return PassbookQuickAddWidgetState.Empty
    val currentMonth = YearMonth.from(Instant.ofEpochMilli(nowEpochMs).atZone(zoneId))
    var totalSpendPaise = 0L
    var entryCount = 0
    var unconvertedForeignEntryCount = 0
    for (expense in manualCashExpenses) {
        if (!isQualifyingCurrentMonthCashWalletDebit(expense, currentMonth, zoneId)) continue
        val resolvedInrPaise =
            PassbookOfflineFxResolver.resolveInrPaise(
                transaction = expense.toFinancialTransaction(),
                annotation = annotations[expense.id],
                offlineFxRates = offlineFxRates,
            )
        if (resolvedInrPaise != null) {
            totalSpendPaise += resolvedInrPaise
            entryCount++
        } else {
            unconvertedForeignEntryCount++
        }
    }
    if (entryCount == 0 && unconvertedForeignEntryCount == 0) {
        return PassbookQuickAddWidgetState.Empty
    }
    return PassbookQuickAddWidgetState.Content(
        monthCashSpendPaise = totalSpendPaise,
        monthCashEntryCount = entryCount,
        unconvertedForeignEntryCount = unconvertedForeignEntryCount,
    )
}

private fun isQualifyingCurrentMonthCashWalletDebit(
    expense: ManualCashExpense,
    currentMonth: YearMonth,
    zoneId: ZoneId,
): Boolean {
    if (expense.isTransfer) return false
    if (expense.state != FinancialTransactionState.POSTED_EXPENSE) return false
    if (expense.direction != TransactionDirection.DEBIT) return false
    if (expense.amountPaise <= 0L) return false
    val resolvedAccountId = PassbookLocalMetadataJsonCodec.normalizeManualAccountId(expense.accountId)
    if (resolvedAccountId != MANUAL_CASH_ACCOUNT_ID) return false
    val expenseMonth = YearMonth.from(Instant.ofEpochMilli(expense.occurredAtEpochMillis).atZone(zoneId))
    return expenseMonth == currentMonth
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

internal data class WidgetManualCashSignature(
    val id: String,
    val amountPaise: Long,
    val occurredAtEpochMillis: Long,
    val state: String,
    val direction: String,
    val accountId: String,
    val currencyCode: String,
)

internal data class WidgetPassbookQuickAddRefreshSignature(
    val manualCashExpenses: List<WidgetManualCashSignature>,
    val billedInrOverrides: List<Pair<String, Long>>,
    val offlineFxRates: List<Pair<String, Long>>,
)

internal fun projectWidgetManualCashSignature(expenses: List<ManualCashExpense>): List<WidgetManualCashSignature> =
    expenses.map { expense ->
        WidgetManualCashSignature(
            id = expense.id,
            amountPaise = expense.amountPaise,
            occurredAtEpochMillis = expense.occurredAtEpochMillis,
            state = expense.state.name,
            direction = expense.direction.name,
            accountId = PassbookLocalMetadataJsonCodec.normalizeManualAccountId(expense.accountId),
            currencyCode = PassbookLocalMetadataJsonCodec.normalizeCurrencyCode(expense.currencyCode),
        )
    }

internal fun projectWidgetPassbookQuickAddRefreshSignature(
    expenses: List<ManualCashExpense>,
    annotations: Map<String, TransactionAnnotation>,
    offlineFxRates: Map<String, OfflineFxRate>,
): WidgetPassbookQuickAddRefreshSignature {
    val manualSignatures = projectWidgetManualCashSignature(expenses)
    val manualIds = manualSignatures.mapTo(HashSet(manualSignatures.size)) { it.id }
    val relevantOverrides =
        annotations
            .asSequence()
            .filter { (txId, annotation) ->
                txId in manualIds && (annotation.billedInrOverridePaise ?: 0L) > 0L
            }.mapNotNull { (txId, annotation) ->
                annotation.billedInrOverridePaise?.let { overridePaise -> txId to overridePaise }
            }.sortedBy { it.first }
            .toList()
    val normalizedRates =
        offlineFxRates
            .values
            .asSequence()
            .filter { it.rateMicroInrPerUnit > 0L }
            .map { rate ->
                InrCurrencyFormatter.normalizeCurrencyCode(rate.currencyCode) to rate.rateMicroInrPerUnit
            }.sortedBy { it.first }
            .toList()
    return WidgetPassbookQuickAddRefreshSignature(
        manualCashExpenses = manualSignatures,
        billedInrOverrides = relevantOverrides,
        offlineFxRates = normalizedRates,
    )
}

@OptIn(FlowPreview::class)
internal suspend fun collectPassbookQuickAddWidgetRefreshes(
    manualCashExpensesFlow: Flow<List<ManualCashExpense>>,
    annotationsFlow: Flow<Map<String, TransactionAnnotation>> = flowOf(emptyMap()),
    offlineFxRatesFlow: Flow<Map<String, OfflineFxRate>> = flowOf(emptyMap()),
    debounceMs: Long = WIDGET_THREADS_DEBOUNCE_MS,
    onRefresh: () -> Unit,
) {
    combine(
        manualCashExpensesFlow,
        annotationsFlow,
        offlineFxRatesFlow,
        ::projectWidgetPassbookQuickAddRefreshSignature,
    ).distinctUntilChanged()
        .drop(1)
        .debounce(debounceMs)
        .collect {
            onRefresh()
        }
}
