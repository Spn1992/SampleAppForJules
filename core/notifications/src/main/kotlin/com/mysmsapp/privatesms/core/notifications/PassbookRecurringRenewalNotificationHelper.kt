package com.mysmsapp.privatesms.core.notifications

import android.app.NotificationManager
import android.content.Context
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local-only payload for posting an offline Passbook recurring renewal reminder notification.
 */
data class PassbookRecurringRenewalNotificationPayload(
    val commitmentKey: String,
    val merchantDisplayName: String,
    val amountPaise: Long,
    val dueLocalDateIso: String,
    val daysUntilDue: Int,
    val currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
)

/**
 * Posts privacy-preserving local Passbook recurring renewal reminder notifications on the
 * existing `bills` notification channel ([ScheduleNotificationHelper.CHANNEL_BILLS]).
 *
 * Privacy invariants:
 * - Always sets `NotificationCompat.VISIBILITY_PRIVATE` with a generic redacted `publicVersion`
 *   that omits merchant names and monetary amounts on the lock screen.
 * - Fails closed (redacts merchant name and monetary amount) when Whole-App Lock is active
 *   ([VaultAuthSessionManager.isWholeAppLocked]), when Finance Lock is active
 *   ([FinanceAuthSessionManager.isFinanceLocked]), when `PassbookPrivacyPreferencesStore`
 *   hide-balances default is enabled (or unreadable), or when
 *   `NotificationPreviewPrivacyMode.redactsNonMessageAlertDetails` is true
 *   (`SHOW_SENDER_ONLY` or `HIDE_SENDER_AND_CONTENT`, or unreadable preview preferences).
 * - Uses a dedicated notification tag prefix (`passbook_recurring_renewal:`) and ID range
 *   (`50_000..59_999`) so cancelling renewal alerts never cancels unrelated `bills` reminders.
 * - Never logs merchant names, monetary amounts, account digits, or SMS bodies.
 */
@Singleton
class PassbookRecurringRenewalNotificationHelper private constructor(
    private val context: Context,
    private val vaultAuthSessionManagerProvider: (() -> VaultAuthSessionManager?)?,
    private val financeAuthSessionManagerProvider: (() -> FinanceAuthSessionManager?)?,
    private val previewPreferencesStoreProvider: (() -> NotificationPreviewPreferencesStore?)?,
    private val passbookPrivacyPreferencesStoreProvider: (() -> PassbookPrivacyPreferencesStore?)?,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        vaultAuthSessionManager: Lazy<VaultAuthSessionManager>,
        financeAuthSessionManager: Lazy<FinanceAuthSessionManager>,
        previewPreferencesStore: Lazy<NotificationPreviewPreferencesStore>,
        passbookPrivacyPreferencesStore: Lazy<PassbookPrivacyPreferencesStore>,
    ) : this(
        context = context,
        vaultAuthSessionManagerProvider = { vaultAuthSessionManager.get() },
        financeAuthSessionManagerProvider = { financeAuthSessionManager.get() },
        previewPreferencesStoreProvider = { previewPreferencesStore.get() },
        passbookPrivacyPreferencesStoreProvider = { passbookPrivacyPreferencesStore.get() },
    )

    constructor(
        context: Context,
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
        financeAuthSessionManager: FinanceAuthSessionManager? = null,
        previewPreferencesStore: NotificationPreviewPreferencesStore? = null,
        passbookPrivacyPreferencesStore: PassbookPrivacyPreferencesStore? = null,
    ) : this(
        context = context,
        vaultAuthSessionManagerProvider = vaultAuthSessionManager?.let { manager -> { manager } },
        financeAuthSessionManagerProvider = financeAuthSessionManager?.let { manager -> { manager } },
        previewPreferencesStoreProvider = previewPreferencesStore?.let { store -> { store } },
        passbookPrivacyPreferencesStoreProvider = passbookPrivacyPreferencesStore?.let { store -> { store } },
    )

    fun ensureChannelsRegistered() {
        NotificationChannelSupport.ensureChannelsRegistered(context)
    }

    suspend fun postRenewalNotification(payload: PassbookRecurringRenewalNotificationPayload): Boolean {
        val normalizedKey = payload.commitmentKey.trim()
        if (normalizedKey.isEmpty()) return false
        ensureChannelsRegistered()
        if (!NotificationChannelSupport.canPostNotifications(context)) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false

        val shouldRedact =
            NotificationPrivacyLockSupport.shouldRedactFinancialAlertDetails(
                vaultAuthSessionManagerProvider = vaultAuthSessionManagerProvider,
                financeAuthSessionManagerProvider = financeAuthSessionManagerProvider,
                previewPreferencesStoreProvider = previewPreferencesStoreProvider,
                passbookPrivacyPreferencesStoreProvider = passbookPrivacyPreferencesStoreProvider,
            )

        val redactedTitle = context.getString(R.string.notification_recurring_renewal_redacted_title)
        val redactedBody = context.getString(R.string.notification_recurring_renewal_redacted_body)

        val (contentTitle, contentBody) =
            if (shouldRedact) {
                redactedTitle to redactedBody
            } else {
                buildUnlockedCopy(payload)
            }

        val notificationId = notificationIdFor(normalizedKey)
        val notificationTag = notificationTagFor(normalizedKey)
        val notification =
            PassbookNotificationSupport.buildPrivatePassbookReminderNotification(
                context = context,
                channelId = ScheduleNotificationHelper.CHANNEL_BILLS,
                notificationId = notificationId,
                contentTitle = contentTitle,
                contentBody = contentBody,
                redactedTitle = redactedTitle,
                redactedBody = redactedBody,
            )

        manager.notify(notificationTag, notificationId, notification)
        return true
    }

    fun cancelRenewalNotification(commitmentKey: String) {
        val normalizedKey = commitmentKey.trim()
        if (normalizedKey.isEmpty()) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(notificationTagFor(normalizedKey), notificationIdFor(normalizedKey))
    }

    fun cancelAllRenewalNotifications() {
        cancelAllRenewalNotifications(context)
    }

    private fun buildUnlockedCopy(payload: PassbookRecurringRenewalNotificationPayload): Pair<String, String> {
        val merchantLabel =
            payload.merchantDisplayName
                .trim()
                .ifEmpty { context.getString(R.string.notification_recurring_renewal_redacted_title) }
        val amountLabel =
            formatRenewalAmountForLocale(
                amountMinorUnits = payload.amountPaise,
                currencyCode = payload.currencyCode,
                locale = Locale.getDefault(),
            )
        val clampedDays = payload.daysUntilDue.coerceAtLeast(0)
        return when (clampedDays) {
            0 -> {
                context.getString(R.string.notification_recurring_renewal_due_today_title, merchantLabel) to
                    context.getString(R.string.notification_recurring_renewal_due_today_body, amountLabel)
            }

            1 -> {
                context.getString(R.string.notification_recurring_renewal_due_tomorrow_title, merchantLabel) to
                    context.getString(R.string.notification_recurring_renewal_due_tomorrow_body, amountLabel)
            }

            else -> {
                context.getString(R.string.notification_recurring_renewal_due_in_days_title, merchantLabel, clampedDays) to
                    context.getString(R.string.notification_recurring_renewal_due_in_days_body, amountLabel, clampedDays)
            }
        }
    }

    companion object {
        const val NOTIFICATION_TAG_PREFIX: String = "passbook_recurring_renewal:"
        private const val NOTIFICATION_ID_BASE = 50_000
        private const val NOTIFICATION_ID_SPAN = 10_000

        internal fun formatRenewalAmountForLocale(
            amountMinorUnits: Long,
            currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
            locale: Locale = Locale.getDefault(),
        ): String {
            val normalizedCode = InrCurrencyFormatter.normalizeCurrencyCode(currencyCode)
            return runCatching {
                val currency = Currency.getInstance(normalizedCode)
                val formatter = NumberFormat.getCurrencyInstance(locale)
                formatter.currency = currency
                if (InrCurrencyFormatter.isZeroDecimalCurrency(normalizedCode) || currency.defaultFractionDigits == 0) {
                    formatter.minimumFractionDigits = 0
                    formatter.maximumFractionDigits = 0
                    formatter.format(amountMinorUnits)
                } else {
                    val hasMinorUnits = amountMinorUnits % 100L != 0L
                    formatter.maximumFractionDigits = currency.defaultFractionDigits.coerceAtLeast(0)
                    formatter.minimumFractionDigits = if (hasMinorUnits) formatter.maximumFractionDigits else 0
                    formatter.format(amountMinorUnits / 100.0)
                }
            }.getOrElse {
                InrCurrencyFormatter.formatAmount(
                    amountMinorUnits = amountMinorUnits,
                    currencyCode = normalizedCode,
                )
            }
        }

        fun notificationTagFor(commitmentKey: String): String = "$NOTIFICATION_TAG_PREFIX${commitmentKey.trim()}"

        fun notificationIdFor(commitmentKey: String): Int =
            PassbookNotificationSupport.stableNotificationId(
                key = commitmentKey.trim(),
                baseId = NOTIFICATION_ID_BASE,
                span = NOTIFICATION_ID_SPAN,
            )

        fun cancelAllRenewalNotifications(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val activeRenewals =
                runCatching {
                    manager.activeNotifications
                        .filter { sbn ->
                            sbn.tag?.startsWith(NOTIFICATION_TAG_PREFIX) == true
                        }.map { sbn -> sbn.tag to sbn.id }
                }.getOrDefault(emptyList())
            for ((tag, id) in activeRenewals) {
                manager.cancel(tag, id)
            }
        }
    }
}
