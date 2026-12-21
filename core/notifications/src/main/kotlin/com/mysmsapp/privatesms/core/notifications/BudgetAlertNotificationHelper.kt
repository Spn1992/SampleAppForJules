package com.mysmsapp.privatesms.core.notifications

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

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
 *   or when `NotificationPreviewPrivacyMode` is `HIDE_SENDER_AND_CONTENT`.
 * - Never logs rupee amounts, category names, merchant names, account digits, or SMS bodies.
 */
@Singleton
class BudgetAlertNotificationHelper private constructor(
    private val context: Context,
    private val vaultAuthSessionManagerProvider: (() -> VaultAuthSessionManager?)?,
    private val financeAuthSessionManagerProvider: (() -> FinanceAuthSessionManager?)?,
    private val previewPreferencesStoreProvider: (() -> NotificationPreviewPreferencesStore?)?,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        vaultAuthSessionManager: Lazy<VaultAuthSessionManager>,
        financeAuthSessionManager: Lazy<FinanceAuthSessionManager>,
        previewPreferencesStore: Lazy<NotificationPreviewPreferencesStore>,
    ) : this(
        context = context,
        vaultAuthSessionManagerProvider = { vaultAuthSessionManager.get() },
        financeAuthSessionManagerProvider = { financeAuthSessionManager.get() },
        previewPreferencesStoreProvider = { previewPreferencesStore.get() },
    )

    constructor(
        context: Context,
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
        previewPreferencesStore: NotificationPreviewPreferencesStore? = null,
        financeAuthSessionManager: FinanceAuthSessionManager? = null,
    ) : this(
        context = context,
        vaultAuthSessionManagerProvider = vaultAuthSessionManager?.let { manager -> { manager } },
        financeAuthSessionManagerProvider = financeAuthSessionManager?.let { manager -> { manager } },
        previewPreferencesStoreProvider = previewPreferencesStore?.let { store -> { store } },
    )

    private val isWholeAppLocked: Boolean
        get() =
            runCatching { vaultAuthSessionManagerProvider?.invoke() }.fold(
                onSuccess = { manager -> manager?.isWholeAppLocked() == true },
                onFailure = { true },
            )

    private val isFinanceLocked: Boolean
        get() =
            runCatching { financeAuthSessionManagerProvider?.invoke() }.fold(
                onSuccess = { manager -> manager?.isFinanceLocked() == true },
                onFailure = { true },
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

        val previewMode =
            NotificationPreviewPrivacyModeResolver.resolveSuspend(
                preferencesStore = runCatching { previewPreferencesStoreProvider?.invoke() }.getOrNull(),
                stores = null,
            )
        val shouldRedact =
            isWholeAppLocked ||
                isFinanceLocked ||
                previewMode == NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT

        val redactedTitle = context.getString(R.string.notification_budget_alert_redacted_title)
        val redactedBody = context.getString(R.string.notification_budget_alert_redacted_body)

        val (contentTitle, contentBody) =
            if (shouldRedact) {
                redactedTitle to redactedBody
            } else {
                buildUnlockedCopy(payload)
            }

        val notificationId = notificationIdFor(payload.yearMonth, payload.scopeKey)
        val publicFallback =
            NotificationCompat
                .Builder(context, NotificationChannelRouter.CHANNEL_BUDGET_ALERTS)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(redactedTitle)
                .setContentText(redactedBody)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .build()

        val notification =
            NotificationCompat
                .Builder(context, NotificationChannelRouter.CHANNEL_BUDGET_ALERTS)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(contentTitle)
                .setContentText(contentBody)
                .setStyle(NotificationCompat.BigTextStyle().bigText(contentBody))
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicFallback)
                .setAutoCancel(true)
                .apply {
                    buildPassbookLaunchPendingIntent(notificationId)?.let { setContentIntent(it) }
                }.build()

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

    private fun buildPassbookLaunchPendingIntent(requestCode: Int): PendingIntent? {
        val launchIntent =
            context.packageManager
                .getLaunchIntentForPackage(context.packageName)
                ?.apply {
                    flags =
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(
                        NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION,
                        NotificationActionContract.DESTINATION_PASSBOOK,
                    )
                } ?: return null
        return PendingIntent.getActivity(
            context,
            requestCode,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        private const val NOTIFICATION_ID_BASE = 40_000
        private const val NOTIFICATION_ID_SPAN = 10_000

        fun notificationIdFor(
            yearMonth: String,
            scopeKey: String,
        ): Int {
            val hash = "$yearMonth:$scopeKey".hashCode()
            val positiveMod = abs(hash.toLong() % NOTIFICATION_ID_SPAN).toInt()
            return NOTIFICATION_ID_BASE + positiveMod
        }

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
