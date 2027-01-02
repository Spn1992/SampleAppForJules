package com.mysmsapp.privatesms

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.database.ActiveBillReminderSummary
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal const val MAX_UPCOMING_BILLS_WIDGET_ROWS = 5
private const val BILLS_WIDGET_BADGE_MAX_DISPLAY = 99
private const val BILLS_WIDGET_OPEN_REMINDERS_REQUEST_CODE = 7300
private const val BILLS_WIDGET_ROW_REQUEST_CODE_BASE = 7400
internal const val DEFAULT_UPCOMING_BILL_TITLE = "Bill reminder"

internal data class UpcomingBillWidgetRow(
    val reminderId: String,
    val displayTitle: String,
    val dueEpochMs: Long,
    val remainingAmountPaise: Long?,
    val isOverdue: Boolean,
)

internal sealed interface UpcomingBillsWidgetState {
    data object Locked : UpcomingBillsWidgetState

    data object PreviewsHidden : UpcomingBillsWidgetState

    data object LoadError : UpcomingBillsWidgetState

    data object Empty : UpcomingBillsWidgetState

    data class Content(
        val unpaidBillsCount: Int,
        val overdueBillsCount: Int,
        val unpaidBillsTotalPaise: Long?,
        val hideBalances: Boolean,
        val rows: List<UpcomingBillWidgetRow>,
    ) : UpcomingBillsWidgetState
}

@Suppress("LongParameterList")
internal data class UpcomingBillsWidgetDependencies(
    val vaultAuthSessionManager: VaultAuthSessionManager,
    val financeAuthSessionManager: FinanceAuthSessionManager,
    val reminderScheduleDao: ReminderScheduleDao,
    val vaultMembershipResolver: VaultMembershipResolver? = null,
    val passbookPrivacyPreferencesStore: PassbookPrivacyPreferencesStore? = null,
    val previewPreferencesStore: NotificationPreviewPreferencesStore? = null,
    val hideBalancesOverride: (suspend () -> Boolean)? = null,
    val nowEpochMs: Long = System.currentTimeMillis(),
    val defaultBillTitle: String = DEFAULT_UPCOMING_BILL_TITLE,
)

internal suspend fun loadUpcomingBillsWidgetState(
    isUserUnlocked: Boolean,
    dependencies: UpcomingBillsWidgetDependencies,
): UpcomingBillsWidgetState {
    if (!isUserUnlocked) return UpcomingBillsWidgetState.Locked

    val vaultAuth = dependencies.vaultAuthSessionManager
    val financeAuth = dependencies.financeAuthSessionManager
    vaultAuth.awaitHydration()
    financeAuth.awaitHydration()

    if (shouldRedactFinanceWidget(vaultAuth, financeAuth)) {
        return UpcomingBillsWidgetState.Locked
    }

    val previewPrivacyMode =
        resolveUpcomingBillsPreviewPrivacyMode(dependencies.previewPreferencesStore)
            ?: return UpcomingBillsWidgetState.LoadError
    if (previewPrivacyMode.redactsNonMessageAlertDetails) {
        return UpcomingBillsWidgetState.PreviewsHidden
    }

    val hideBalances =
        resolveFinanceWidgetHideBalancesPreference(
            store = dependencies.passbookPrivacyPreferencesStore,
            override = dependencies.hideBalancesOverride,
        ) ?: return UpcomingBillsWidgetState.LoadError

    val vaultSnapshot =
        resolveUpcomingBillsVaultSnapshot(dependencies.vaultMembershipResolver)
            ?: return UpcomingBillsWidgetState.LoadError

    val activeBills =
        runCatching {
            dependencies.reminderScheduleDao.observeActiveBillSummaries().first()
        }.getOrElse { throwable ->
            if (throwable is CancellationException) throw throwable
            return UpcomingBillsWidgetState.LoadError
        }
    val visibleBills =
        if (vaultSnapshot.isEmpty || activeBills.isEmpty()) {
            activeBills
        } else {
            activeBills.filterNot { bill ->
                vaultSnapshot.isVaulted(
                    threadId = bill.sourceThreadId,
                    normalizedSenderKey = bill.normalizedSenderKey,
                    senderAddress = bill.conversationSender,
                )
            }
        }
    return buildUpcomingBillsContentState(
        activeBills = visibleBills,
        hideBalances = hideBalances,
        nowEpochMs = dependencies.nowEpochMs,
        defaultBillTitle = dependencies.defaultBillTitle,
    )
}

@Suppress("TooGenericExceptionCaught")
private suspend fun resolveUpcomingBillsVaultSnapshot(vaultMembershipResolver: VaultMembershipResolver?): VaultMembershipSnapshot? {
    val resolver = vaultMembershipResolver ?: return VaultMembershipSnapshot.EMPTY
    return try {
        resolver.loadSnapshot()
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        null
    }
}

internal fun shouldRedactFinanceWidget(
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

private suspend fun resolveUpcomingBillsPreviewPrivacyMode(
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

internal suspend fun resolveFinanceWidgetHideBalancesPreference(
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

internal fun buildUpcomingBillsContentState(
    activeBills: List<ActiveBillReminderSummary>,
    hideBalances: Boolean,
    nowEpochMs: Long,
    defaultBillTitle: String = DEFAULT_UPCOMING_BILL_TITLE,
): UpcomingBillsWidgetState {
    if (activeBills.isEmpty()) return UpcomingBillsWidgetState.Empty

    var unpaidBillsTotalPaise = 0L
    var hasPricedBill = false
    var overdueBillsCount = 0
    val mappedRows =
        activeBills.map { bill ->
            val remaining = bill.remainingAmountPaise
            if (remaining != null && remaining > 0L) {
                unpaidBillsTotalPaise += remaining
                hasPricedBill = true
            }
            val isOverdue = bill.eventEpochMillis in 1L until nowEpochMs
            if (isOverdue) {
                overdueBillsCount++
            }
            val title =
                bill.title
                    .trim()
                    .ifBlank { bill.providerName?.trim().orEmpty() }
                    .ifBlank { defaultBillTitle.ifBlank { DEFAULT_UPCOMING_BILL_TITLE } }
            UpcomingBillWidgetRow(
                reminderId = bill.reminderId,
                displayTitle = title,
                dueEpochMs = bill.eventEpochMillis,
                remainingAmountPaise = remaining,
                isOverdue = isOverdue,
            )
        }

    val sortedRows =
        mappedRows
            .sortedWith(
                compareBy<UpcomingBillWidgetRow> { row ->
                    if (row.dueEpochMs > 0L) row.dueEpochMs else Long.MAX_VALUE
                }.thenBy { it.displayTitle.lowercase(Locale.ROOT) }
                    .thenBy { it.reminderId },
            ).take(MAX_UPCOMING_BILLS_WIDGET_ROWS)

    return UpcomingBillsWidgetState.Content(
        unpaidBillsCount = activeBills.size,
        overdueBillsCount = overdueBillsCount,
        unpaidBillsTotalPaise = unpaidBillsTotalPaise.takeIf { hasPricedBill },
        hideBalances = hideBalances,
        rows = sortedRows,
    )
}

internal object UpcomingBillsWidgetRenderer {
    private val rowViewIds: List<BillRowViewIds> =
        listOf(
            BillRowViewIds(
                containerId = R.id.widget_bills_row_0,
                titleId = R.id.widget_bills_row_0_title,
                amountId = R.id.widget_bills_row_0_amount,
                dueId = R.id.widget_bills_row_0_due,
            ),
            BillRowViewIds(
                containerId = R.id.widget_bills_row_1,
                titleId = R.id.widget_bills_row_1_title,
                amountId = R.id.widget_bills_row_1_amount,
                dueId = R.id.widget_bills_row_1_due,
            ),
            BillRowViewIds(
                containerId = R.id.widget_bills_row_2,
                titleId = R.id.widget_bills_row_2_title,
                amountId = R.id.widget_bills_row_2_amount,
                dueId = R.id.widget_bills_row_2_due,
            ),
            BillRowViewIds(
                containerId = R.id.widget_bills_row_3,
                titleId = R.id.widget_bills_row_3_title,
                amountId = R.id.widget_bills_row_3_amount,
                dueId = R.id.widget_bills_row_3_due,
            ),
            BillRowViewIds(
                containerId = R.id.widget_bills_row_4,
                titleId = R.id.widget_bills_row_4_title,
                amountId = R.id.widget_bills_row_4_amount,
                dueId = R.id.widget_bills_row_4_due,
            ),
        )

    fun buildRemoteViews(
        context: Context,
        state: UpcomingBillsWidgetState,
        nowEpochMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_upcoming_bills)
        val openRemindersPendingIntent = buildOpenRemindersPendingIntent(context)
        views.setOnClickPendingIntent(R.id.widget_bills_root, openRemindersPendingIntent)
        views.setOnClickPendingIntent(R.id.widget_bills_header, openRemindersPendingIntent)
        views.setOnClickPendingIntent(R.id.widget_bills_locked_container, openRemindersPendingIntent)
        views.setOnClickPendingIntent(R.id.widget_bills_empty_container, openRemindersPendingIntent)
        views.setOnClickPendingIntent(R.id.widget_bills_rows_container, openRemindersPendingIntent)

        clearAllHeaderAndRowSlots(views)
        when (state) {
            UpcomingBillsWidgetState.Locked ->
                bindRedactedState(
                    context = context,
                    views = views,
                    titleResId = R.string.widget_bills_locked_title,
                    subtitleResId = R.string.widget_bills_locked_subtitle,
                )
            UpcomingBillsWidgetState.PreviewsHidden ->
                bindRedactedState(
                    context = context,
                    views = views,
                    titleResId = R.string.widget_bills_previews_hidden_title,
                    subtitleResId = R.string.widget_bills_previews_hidden_subtitle,
                )
            UpcomingBillsWidgetState.LoadError ->
                bindRedactedState(
                    context = context,
                    views = views,
                    titleResId = R.string.widget_bills_load_error_title,
                    subtitleResId = R.string.widget_bills_load_error_subtitle,
                )
            UpcomingBillsWidgetState.Empty -> bindEmptyState(views)
            is UpcomingBillsWidgetState.Content -> bindContentState(context, views, state, nowEpochMs, zoneId)
        }
        return views
    }

    private fun clearAllHeaderAndRowSlots(views: RemoteViews) {
        views.setViewVisibility(R.id.widget_bills_summary_row, View.GONE)
        views.setViewVisibility(R.id.widget_bills_unpaid_count_badge, View.GONE)
        views.setTextViewText(R.id.widget_bills_unpaid_count_badge, "")
        views.setContentDescription(R.id.widget_bills_unpaid_count_badge, null)
        views.setViewVisibility(R.id.widget_bills_overdue_badge, View.GONE)
        views.setTextViewText(R.id.widget_bills_overdue_badge, "")
        views.setContentDescription(R.id.widget_bills_overdue_badge, null)
        views.setTextViewText(R.id.widget_bills_total_amount, "")
        views.setContentDescription(R.id.widget_bills_total_amount, null)
        views.setTextViewText(R.id.widget_bills_locked_title, "")
        views.setTextViewText(R.id.widget_bills_locked_subtitle, "")

        for (ids in rowViewIds) {
            views.setViewVisibility(ids.containerId, View.GONE)
            views.setTextViewText(ids.titleId, "")
            views.setContentDescription(ids.titleId, null)
            views.setViewVisibility(ids.amountId, View.GONE)
            views.setTextViewText(ids.amountId, "")
            views.setContentDescription(ids.amountId, null)
            views.setTextViewText(ids.dueId, "")
            views.setContentDescription(ids.dueId, null)
        }
    }

    private fun bindRedactedState(
        context: Context,
        views: RemoteViews,
        titleResId: Int,
        subtitleResId: Int,
    ) {
        views.setViewVisibility(R.id.widget_bills_locked_container, View.VISIBLE)
        views.setViewVisibility(R.id.widget_bills_empty_container, View.GONE)
        views.setViewVisibility(R.id.widget_bills_rows_container, View.GONE)
        views.setTextViewText(R.id.widget_bills_locked_title, context.getString(titleResId))
        views.setTextViewText(R.id.widget_bills_locked_subtitle, context.getString(subtitleResId))
    }

    private fun bindEmptyState(views: RemoteViews) {
        views.setViewVisibility(R.id.widget_bills_locked_container, View.GONE)
        views.setViewVisibility(R.id.widget_bills_empty_container, View.VISIBLE)
        views.setViewVisibility(R.id.widget_bills_rows_container, View.GONE)
    }

    private fun bindContentState(
        context: Context,
        views: RemoteViews,
        state: UpcomingBillsWidgetState.Content,
        nowEpochMs: Long,
        zoneId: ZoneId,
    ) {
        views.setViewVisibility(R.id.widget_bills_locked_container, View.GONE)
        views.setViewVisibility(R.id.widget_bills_empty_container, View.GONE)
        views.setViewVisibility(R.id.widget_bills_rows_container, View.VISIBLE)

        val hiddenAmountCd = context.getString(R.string.widget_bills_hidden_amount_cd)
        views.setTextViewText(
            R.id.widget_bills_unpaid_count_badge,
            formatBillsWidgetBadgeCount(context, state.unpaidBillsCount),
        )
        views.setContentDescription(
            R.id.widget_bills_unpaid_count_badge,
            formatUnpaidBillsCountCd(context, state.unpaidBillsCount),
        )
        views.setViewVisibility(R.id.widget_bills_unpaid_count_badge, View.VISIBLE)

        if (state.overdueBillsCount > 0) {
            val overdueCountText = formatBillsWidgetBadgeCount(context, state.overdueBillsCount)
            views.setTextViewText(
                R.id.widget_bills_overdue_badge,
                context.getString(R.string.widget_bills_overdue_badge, overdueCountText),
            )
            views.setContentDescription(
                R.id.widget_bills_overdue_badge,
                formatOverdueBillsCountCd(context, state.overdueBillsCount),
            )
            views.setViewVisibility(R.id.widget_bills_overdue_badge, View.VISIBLE)
        }

        val unpaidTotalPaise = state.unpaidBillsTotalPaise
        if (unpaidTotalPaise != null) {
            val totalDisplay =
                InrCurrencyFormatter.formatMaskedAmountDisplay(
                    paise = unpaidTotalPaise,
                    hideBalances = state.hideBalances,
                    hiddenAmountLabel = hiddenAmountCd,
                )
            views.setTextViewText(R.id.widget_bills_total_amount, totalDisplay.visualText)
            views.setContentDescription(
                R.id.widget_bills_total_amount,
                context.getString(R.string.widget_bills_total_remaining_cd, totalDisplay.spokenText),
            )
            views.setViewVisibility(R.id.widget_bills_summary_row, View.VISIBLE)
        }

        val overdueColor = ContextCompat.getColor(context, R.color.widget_overdue_text)
        val secondaryColor = ContextCompat.getColor(context, R.color.widget_secondary_text)

        state.rows.take(rowViewIds.size).forEachIndexed { index, row ->
            bindBillRow(
                context = context,
                views = views,
                ids = rowViewIds[index],
                row = row,
                index = index,
                hideBalances = state.hideBalances,
                hiddenAmountCd = hiddenAmountCd,
                overdueColor = overdueColor,
                secondaryColor = secondaryColor,
                nowEpochMs = nowEpochMs,
                zoneId = zoneId,
            )
        }
    }

    @Suppress("LongParameterList")
    private fun bindBillRow(
        context: Context,
        views: RemoteViews,
        ids: BillRowViewIds,
        row: UpcomingBillWidgetRow,
        index: Int,
        hideBalances: Boolean,
        hiddenAmountCd: String,
        overdueColor: Int,
        secondaryColor: Int,
        nowEpochMs: Long,
        zoneId: ZoneId,
    ) {
        views.setViewVisibility(ids.containerId, View.VISIBLE)
        views.setTextViewText(ids.titleId, row.displayTitle)
        views.setTextViewText(
            ids.dueId,
            formatBillDueStatus(
                context = context,
                dueEpochMs = row.dueEpochMs,
                isOverdue = row.isOverdue,
                nowEpochMs = nowEpochMs,
                zoneId = zoneId,
            ),
        )
        views.setTextColor(ids.dueId, if (row.isOverdue) overdueColor else secondaryColor)

        val remaining = row.remainingAmountPaise
        if (remaining != null) {
            val amountDisplay =
                InrCurrencyFormatter.formatMaskedAmountDisplay(
                    paise = remaining,
                    hideBalances = hideBalances,
                    hiddenAmountLabel = hiddenAmountCd,
                )
            views.setTextViewText(ids.amountId, amountDisplay.visualText)
            views.setContentDescription(ids.amountId, amountDisplay.spokenText)
            views.setViewVisibility(ids.amountId, View.VISIBLE)
        }
        views.setOnClickPendingIntent(
            ids.containerId,
            buildOpenRemindersRowPendingIntent(context, index, row.reminderId),
        )
    }

    internal fun buildOpenRemindersIntent(
        context: Context,
        reminderId: String? = null,
    ): Intent =
        Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(
                NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION,
                NotificationActionContract.DESTINATION_REMINDERS,
            )
            reminderId
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { targetId ->
                    putExtra(NotificationActionContract.EXTRA_REMINDER_ID, targetId)
                }
        }

    private fun buildOpenRemindersPendingIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            BILLS_WIDGET_OPEN_REMINDERS_REQUEST_CODE,
            buildOpenRemindersIntent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun buildOpenRemindersRowPendingIntent(
        context: Context,
        index: Int,
        reminderId: String,
    ): PendingIntent =
        PendingIntent.getActivity(
            context,
            BILLS_WIDGET_ROW_REQUEST_CODE_BASE + index,
            buildOpenRemindersIntent(context, reminderId = reminderId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private data class BillRowViewIds(
        val containerId: Int,
        val titleId: Int,
        val amountId: Int,
        val dueId: Int,
    )
}

private fun formatBillsWidgetBadgeCount(
    context: Context,
    count: Int,
): String =
    if (count > BILLS_WIDGET_BADGE_MAX_DISPLAY) {
        context.getString(R.string.widget_unread_overflow)
    } else {
        count.coerceAtLeast(1).toString()
    }

private fun formatUnpaidBillsCountCd(
    context: Context,
    count: Int,
): String =
    if (count > BILLS_WIDGET_BADGE_MAX_DISPLAY) {
        context.getString(R.string.widget_bills_unpaid_count_overflow_cd)
    } else {
        val normalized = count.coerceAtLeast(1)
        context.resources.getQuantityString(R.plurals.widget_bills_unpaid_count_cd, normalized, normalized)
    }

private fun formatOverdueBillsCountCd(
    context: Context,
    count: Int,
): String =
    if (count > BILLS_WIDGET_BADGE_MAX_DISPLAY) {
        context.getString(R.string.widget_bills_overdue_count_overflow_cd)
    } else {
        val normalized = count.coerceAtLeast(1)
        context.resources.getQuantityString(R.plurals.widget_bills_overdue_count_cd, normalized, normalized)
    }

private val BILLS_WIDGET_DATE_FORMATTERS = ConcurrentHashMap<Locale, DateTimeFormatter>()
private val BILLS_WIDGET_DATE_WITH_YEAR_FORMATTERS = ConcurrentHashMap<Locale, DateTimeFormatter>()

internal fun formatBillDueStatus(
    context: Context,
    dueEpochMs: Long,
    isOverdue: Boolean,
    nowEpochMs: Long = System.currentTimeMillis(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): String {
    if (dueEpochMs <= 0L) {
        return if (isOverdue) context.getString(R.string.widget_bills_overdue_label) else ""
    }
    val nowDate = Instant.ofEpochMilli(nowEpochMs).atZone(zoneId).toLocalDate()
    val dueDate = Instant.ofEpochMilli(dueEpochMs).atZone(zoneId).toLocalDate()
    val daysDiff = ChronoUnit.DAYS.between(nowDate, dueDate)
    val locale = Locale.getDefault()
    val formatter =
        if (dueDate.year == nowDate.year) {
            BILLS_WIDGET_DATE_FORMATTERS.computeIfAbsent(locale) { targetLocale ->
                DateTimeFormatter.ofPattern("MMM d", targetLocale)
            }
        } else {
            BILLS_WIDGET_DATE_WITH_YEAR_FORMATTERS.computeIfAbsent(locale) { targetLocale ->
                DateTimeFormatter.ofPattern("MMM d, yyyy", targetLocale)
            }
        }
    val dateText = dueDate.format(formatter)
    return when {
        isOverdue && daysDiff < 0L -> {
            val overdueDays = (-daysDiff).coerceAtMost(Int.MAX_VALUE.toLong()).toInt().coerceAtLeast(1)
            context.resources.getQuantityString(R.plurals.widget_bills_overdue_days, overdueDays, overdueDays, dateText)
        }
        isOverdue && daysDiff == 0L -> context.getString(R.string.widget_bills_overdue_today)
        isOverdue -> context.getString(R.string.widget_bills_overdue_with_date, dateText)
        daysDiff == 0L -> context.getString(R.string.widget_bills_due_today)
        daysDiff == 1L -> context.getString(R.string.widget_bills_due_tomorrow)
        else -> context.getString(R.string.widget_bills_due_date, dateText)
    }
}
