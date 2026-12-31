package com.mysmsapp.privatesms.core.notifications

import android.app.NotificationManager
import android.content.Context
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local-only payload for posting a proactive Passbook monthly budget threshold notification.
 */
data class BudgetAlertNotificationPayload(
    val scopeKey: String,
    val yearMonth: String,
    val scopeLabel: String?,
    val isExceeded: Boolean,
    val utilizationPercent: Int,
    val spentPaise: Long,
    val limitPaise: Long,
    val overspentPaise: Long,
)

/**
 * Posts privacy-preserving monthly Passbook budget threshold notifications on the dedicated
 * `budget_alerts` notification channel.
 *
 * Privacy invariants:
 * - Always sets `NotificationCompat.VISIBILITY_PRIVATE` with a generic redacted `publicVersion`
 *   that omits rupee amounts and category labels on the lock screen.
 * - Fails closed when Whole-App Lock is active (`VaultAuthSessionManager.isWholeAppLocked()`),
 *   when Finance Lock is active (`FinanceAuthSessionManager.isFinanceLocked()`),
 *   when `PassbookPrivacyPreferencesStore` hide-balances default is enabled (or unreadable),
 *   or when `NotificationPreviewPrivacyMode.redactsNonMessageAlertDetails` is true
 *   (`SHOW_SENDER_ONLY` or `HIDE_SENDER_AND_CONTENT`, or unreadable preview preferences).
 * - Never logs rupee amounts, category names, merchant names, account digits, or SMS bodies.
 */
@Singleton
class BudgetAlertNotificationHelper private constructor(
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
        previewPreferencesStore: NotificationPreviewPreferencesStore? = null,
        financeAuthSessionManager: FinanceAuthSessionManager? = null,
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

    fun cancelActiveBudgetAlertNotifications() {
        cancelActiveBudgetAlertNotifications(context)
    }

    suspend fun postBudgetAlertNotification(payload: BudgetAlertNotificationPayload): Boolean {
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

        val redactedTitle = context.getString(R.string.notification_budget_alert_redacted_title)
        val redactedBody = context.getString(R.string.notification_budget_alert_redacted_body)

        val (contentTitle, contentBody) =
            if (shouldRedact) {
                redactedTitle to redactedBody
            } else {
                buildUnlockedCopy(payload)
            }

        val notificationId = notificationIdFor(payload.yearMonth, payload.scopeKey)
        val notification =
            PassbookNotificationSupport.buildPrivatePassbookReminderNotification(
                context = context,
                channelId = NotificationChannelRouter.CHANNEL_BUDGET_ALERTS,
                notificationId = notificationId,
                contentTitle = contentTitle,
                contentBody = contentBody,
                redactedTitle = redactedTitle,
                redactedBody = redactedBody,
            )

        manager.notify(notificationId, notification)
        return true
    }

    private fun buildUnlockedCopy(payload: BudgetAlertNotificationPayload): Pair<String, String> {
        val scopeLabel =
            payload.scopeLabel
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: context.getString(R.string.notification_budget_alert_overall_label)
        val spentLabel = InrCurrencyFormatter.formatRupeesFromPaise(payload.spentPaise)
        val limitLabel = InrCurrencyFormatter.formatRupeesFromPaise(payload.limitPaise)
        return if (payload.isExceeded) {
            val overspentLabel = InrCurrencyFormatter.formatRupeesFromPaise(payload.overspentPaise)
            val title =
                context.getString(
                    R.string.notification_budget_alert_exceeded_title,
                    scopeLabel,
                    payload.utilizationPercent,
                )
            val body =
                context.getString(
                    R.string.notification_budget_alert_exceeded_body,
                    overspentLabel,
                    spentLabel,
                    limitLabel,
                )
            title to body
        } else {
            val title =
                context.getString(
                    R.string.notification_budget_alert_warning_title,
                    scopeLabel,
                    payload.utilizationPercent,
                )
            val body =
                context.getString(
                    R.string.notification_budget_alert_warning_body,
                    spentLabel,
                    limitLabel,
                )
            title to body
        }
    }

    companion object {
        private const val NOTIFICATION_ID_BASE = 40_000
        private const val NOTIFICATION_ID_SPAN = 10_000

        fun notificationIdFor(
            yearMonth: String,
            scopeKey: String,
        ): Int =
            PassbookNotificationSupport.stableNotificationId(
                key = "$yearMonth:$scopeKey",
                baseId = NOTIFICATION_ID_BASE,
                span = NOTIFICATION_ID_SPAN,
            )

        fun cancelActiveBudgetAlertNotifications(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val activeBudgetIds =
                runCatching {
                    manager.activeNotifications
                        .filter { sbn -> sbn.notification.channelId == NotificationChannelRouter.CHANNEL_BUDGET_ALERTS }
                        .map { it.id }
                }.getOrDefault(emptyList())
            for (id in activeBudgetIds) {
                manager.cancel(id)
            }
        }
    }
}
