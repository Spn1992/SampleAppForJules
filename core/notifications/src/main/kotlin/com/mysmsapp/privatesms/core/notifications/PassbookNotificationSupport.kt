package com.mysmsapp.privatesms.core.notifications

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.service.notification.StatusBarNotification
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import dagger.Lazy
import kotlin.math.abs

/**
 * Shared provider holder for fail-closed privacy lock evaluation across Passbook notification
 * helpers. Keeps [Lazy.get] deferred until dispatch time so a throwing provider fails closed.
 */
internal class PassbookPrivacyProviders private constructor(
    val vaultAuthSessionManagerProvider: (() -> VaultAuthSessionManager?)?,
    val financeAuthSessionManagerProvider: (() -> FinanceAuthSessionManager?)?,
    val previewPreferencesStoreProvider: (() -> NotificationPreviewPreferencesStore?)?,
    val passbookPrivacyPreferencesStoreProvider: (() -> PassbookPrivacyPreferencesStore?)?,
) {
    companion object {
        fun fromLazy(
            vaultAuthSessionManager: Lazy<VaultAuthSessionManager>,
            financeAuthSessionManager: Lazy<FinanceAuthSessionManager>,
            previewPreferencesStore: Lazy<NotificationPreviewPreferencesStore>,
            passbookPrivacyPreferencesStore: Lazy<PassbookPrivacyPreferencesStore>,
        ): PassbookPrivacyProviders =
            PassbookPrivacyProviders(
                vaultAuthSessionManagerProvider = { vaultAuthSessionManager.get() },
                financeAuthSessionManagerProvider = { financeAuthSessionManager.get() },
                previewPreferencesStoreProvider = { previewPreferencesStore.get() },
                passbookPrivacyPreferencesStoreProvider = { passbookPrivacyPreferencesStore.get() },
            )

        fun fromNullable(
            vaultAuthSessionManager: VaultAuthSessionManager?,
            financeAuthSessionManager: FinanceAuthSessionManager?,
            previewPreferencesStore: NotificationPreviewPreferencesStore?,
            passbookPrivacyPreferencesStore: PassbookPrivacyPreferencesStore?,
        ): PassbookPrivacyProviders =
            PassbookPrivacyProviders(
                vaultAuthSessionManagerProvider = vaultAuthSessionManager?.let { manager -> { manager } },
                financeAuthSessionManagerProvider = financeAuthSessionManager?.let { manager -> { manager } },
                previewPreferencesStoreProvider = previewPreferencesStore?.let { store -> { store } },
                passbookPrivacyPreferencesStoreProvider = passbookPrivacyPreferencesStore?.let { store -> { store } },
            )
    }
}

/**
 * Shared module-private dispatch, cancellation, builder, and stable ID helper for
 * privacy-preserving Passbook reminder notifications ([BudgetAlertNotificationHelper] and
 * [PassbookRecurringRenewalNotificationHelper]).
 */
internal object PassbookNotificationSupport {
    @Suppress("LongParameterList")
    suspend fun postPrivatePassbookReminderNotification(
        context: Context,
        privacyProviders: PassbookPrivacyProviders,
        channelId: String,
        notificationId: Int,
        @StringRes redactedTitleRes: Int,
        @StringRes redactedBodyRes: Int,
        notificationTag: String? = null,
        buildUnlockedCopy: () -> Pair<String, String>,
    ): Boolean {
        NotificationChannelSupport.ensureChannelsRegistered(context)
        if (!NotificationChannelSupport.canPostNotifications(context)) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false

        val shouldRedact =
            NotificationPrivacyLockSupport.shouldRedactFinancialAlertDetails(
                vaultAuthSessionManagerProvider = privacyProviders.vaultAuthSessionManagerProvider,
                financeAuthSessionManagerProvider = privacyProviders.financeAuthSessionManagerProvider,
                previewPreferencesStoreProvider = privacyProviders.previewPreferencesStoreProvider,
                passbookPrivacyPreferencesStoreProvider = privacyProviders.passbookPrivacyPreferencesStoreProvider,
            )

        val redactedTitle = context.getString(redactedTitleRes)
        val redactedBody = context.getString(redactedBodyRes)

        val (contentTitle, contentBody) =
            if (shouldRedact) {
                redactedTitle to redactedBody
            } else {
                buildUnlockedCopy()
            }

        val notification =
            buildPrivatePassbookReminderNotification(
                context = context,
                channelId = channelId,
                notificationId = notificationId,
                contentTitle = contentTitle,
                contentBody = contentBody,
                redactedTitle = redactedTitle,
                redactedBody = redactedBody,
            )

        if (notificationTag != null) {
            manager.notify(notificationTag, notificationId, notification)
        } else {
            manager.notify(notificationId, notification)
        }
        return true
    }

    fun cancelActiveNotifications(
        context: Context,
        useTag: Boolean = false,
        predicate: (StatusBarNotification) -> Boolean,
    ) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val activeMatches =
            runCatching {
                manager.activeNotifications
                    .filter(predicate)
                    .map { sbn -> sbn.tag to sbn.id }
            }.getOrDefault(emptyList())
        for ((tag, id) in activeMatches) {
            if (useTag) {
                manager.cancel(tag, id)
            } else {
                manager.cancel(id)
            }
        }
    }

    @Suppress("LongParameterList")
    fun buildPrivatePassbookReminderNotification(
        context: Context,
        channelId: String,
        notificationId: Int,
        contentTitle: String,
        contentBody: String,
        redactedTitle: String,
        redactedBody: String,
    ): Notification {
        val publicFallback =
            NotificationCompat
                .Builder(context, channelId)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(redactedTitle)
                .setContentText(redactedBody)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .build()

        return NotificationCompat
            .Builder(context, channelId)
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
    }

    fun stableNotificationId(
        key: String,
        baseId: Int,
        span: Int,
    ): Int {
        val positiveMod = abs(key.hashCode().toLong() % span).toInt()
        return baseId + positiveMod
    }
}
