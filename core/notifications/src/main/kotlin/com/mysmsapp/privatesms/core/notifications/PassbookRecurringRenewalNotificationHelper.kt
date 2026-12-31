package com.mysmsapp.privatesms.core.notifications

import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Local-only payload for posting an offline Passbook recurring renewal reminder notification.
 */
data class PassbookRecurringRenewalNotificationPayload(
    val commitmentKey: String,
    val merchantDisplayName: String,
    val amountPaise: Long,
    val dueLocalDateIso: String,
    val daysUntilDue: Int,
)

/**
 * Posts privacy-preserving local Passbook recurring renewal reminder notifications on the
 * existing `bills` notification channel ([ScheduleNotificationHelper.CHANNEL_BILLS]).
 *
 * Privacy invariants:
 * - Always sets `NotificationCompat.VISIBILITY_PRIVATE` with a generic redacted `publicVersion`
 *   that omits merchant names and rupee amounts on the lock screen.
 * - Fails closed (redacts merchant name and rupee amount) when Whole-App Lock is active
 *   ([VaultAuthSessionManager.isWholeAppLocked]), when Finance Lock is active
 *   ([FinanceAuthSessionManager.isFinanceLocked]), when `PassbookPrivacyPreferencesStore`
 *   hide-balances default is enabled (or unreadable), or when `NotificationPreviewPrivacyMode`
 *   is `HIDE_SENDER_AND_CONTENT`.
 * - Uses a dedicated notification tag prefix (`passbook_recurring_renewal:`) and ID range
 *   (`50_000..59_999`) so cancelling renewal alerts never cancels unrelated `bills` reminders.
 * - Never logs merchant names, rupee amounts, account digits, or SMS bodies.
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

    private val isWholeAppLocked: Boolean
        get() = NotificationPrivacyLockSupport.isWholeAppLocked(vaultAuthSessionManagerProvider)

    private val isFinanceLocked: Boolean
        get() = NotificationPrivacyLockSupport.isFinanceLocked(financeAuthSessionManagerProvider)

    fun ensureChannelsRegistered() {
        NotificationChannelSupport.ensureChannelsRegistered(context)
    }

    suspend fun postRenewalNotification(payload: PassbookRecurringRenewalNotificationPayload): Boolean {
        val normalizedKey = payload.commitmentKey.trim()
        if (normalizedKey.isEmpty()) return false
        ensureChannelsRegistered()
        if (!NotificationChannelSupport.canPostNotifications(context)) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false

        val previewMode =
            NotificationPreviewPrivacyModeResolver.resolveSuspend(
                preferencesStore = runCatching { previewPreferencesStoreProvider?.invoke() }.getOrNull(),
                stores = null,
            )
        val hideBalancesByDefault = resolveHideBalancesDefaultFailClosed()
        val shouldRedact =
            isWholeAppLocked ||
                isFinanceLocked ||
                hideBalancesByDefault ||
                previewMode == NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT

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
        val publicFallback =
            NotificationCompat
                .Builder(context, ScheduleNotificationHelper.CHANNEL_BILLS)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(redactedTitle)
                .setContentText(redactedBody)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .build()

        val notification =
            NotificationCompat
                .Builder(context, ScheduleNotificationHelper.CHANNEL_BILLS)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(contentTitle)
                .setContentText(contentBody)
                .setStyle(NotificationCompat.BigTextStyle().bigText(contentBody))
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicFallback)
                .setAutoCancel(true)
                .apply {
                    NotificationLaunchIntentSupport
                        .buildDestinationLaunchPendingIntent(
                            context = context,
                            requestCode = notificationId,
                            destination = NotificationActionContract.DESTINATION_PASSBOOK,
                        )?.let { setContentIntent(it) }
                }.build()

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

    private suspend fun resolveHideBalancesDefaultFailClosed(): Boolean {
        val provider = passbookPrivacyPreferencesStoreProvider ?: return false
        return try {
            val store = provider.invoke() ?: return false
            store.isHideBalancesDefaultEnabled()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Fail closed when privacy preference storage cannot be read.
            true
        }
    }

    private fun buildUnlockedCopy(payload: PassbookRecurringRenewalNotificationPayload): Pair<String, String> {
        val merchantLabel =
            payload.merchantDisplayName
                .trim()
                .ifEmpty { context.getString(R.string.notification_recurring_renewal_redacted_title) }
        val amountLabel = InrCurrencyFormatter.formatRupeesFromPaise(payload.amountPaise)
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

        fun notificationTagFor(commitmentKey: String): String = "$NOTIFICATION_TAG_PREFIX${commitmentKey.trim()}"

        fun notificationIdFor(commitmentKey: String): Int {
            val hash = commitmentKey.trim().hashCode()
            val positiveMod = abs(hash.toLong() % NOTIFICATION_ID_SPAN).toInt()
            return NOTIFICATION_ID_BASE + positiveMod
        }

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
