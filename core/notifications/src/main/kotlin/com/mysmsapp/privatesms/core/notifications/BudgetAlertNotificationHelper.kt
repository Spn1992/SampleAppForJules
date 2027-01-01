package com.mysmsapp.privatesms.core.notifications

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
    private val privacyProviders: PassbookPrivacyProviders,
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
        privacyProviders =
            PassbookPrivacyProviders.fromLazy(
                vaultAuthSessionManager = vaultAuthSessionManager,
                financeAuthSessionManager = financeAuthSessionManager,
                previewPreferencesStore = previewPreferencesStore,
                passbookPrivacyPreferencesStore = passbookPrivacyPreferencesStore,
            ),
    )

    constructor(
        context: Context,
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
        previewPreferencesStore: NotificationPreviewPreferencesStore? = null,
        financeAuthSessionManager: FinanceAuthSessionManager? = null,
        passbookPrivacyPreferencesStore: PassbookPrivacyPreferencesStore? = null,
    ) : this(
        context = context,
        privacyProviders =
            PassbookPrivacyProviders.fromNullable(
                vaultAuthSessionManager = vaultAuthSessionManager,
                financeAuthSessionManager = financeAuthSessionManager,
                previewPreferencesStore = previewPreferencesStore,
                passbookPrivacyPreferencesStore = passbookPrivacyPreferencesStore,
            ),
    )

    fun ensureChannelsRegistered() {
        NotificationChannelSupport.ensureChannelsRegistered(context)
    }

    fun cancelActiveBudgetAlertNotifications() {
        cancelActiveBudgetAlertNotifications(context)
    }

    suspend fun postBudgetAlertNotification(payload: BudgetAlertNotificationPayload): Boolean =
        PassbookNotificationSupport.postPrivatePassbookReminderNotification(
            context = context,
            privacyProviders = privacyProviders,
            channelId = NotificationChannelRouter.CHANNEL_BUDGET_ALERTS,
            notificationId = notificationIdFor(payload.yearMonth, payload.scopeKey),
            redactedTitleRes = R.string.notification_budget_alert_redacted_title,
            redactedBodyRes = R.string.notification_budget_alert_redacted_body,
            notificationTag = null,
            buildUnlockedCopy = { buildUnlockedCopy(payload) },
        )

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
            PassbookNotificationSupport.cancelActiveNotifications(
                context = context,
                useTag = false,
            ) { sbn ->
                sbn.notification.channelId == NotificationChannelRouter.CHANNEL_BUDGET_ALERTS
            }
        }
    }
}
