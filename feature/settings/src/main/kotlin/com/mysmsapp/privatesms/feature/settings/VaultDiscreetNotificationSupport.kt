package com.mysmsapp.privatesms.feature.settings

import android.app.NotificationManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.notifications.DiscreetVaultNotificationPreferences
import com.mysmsapp.privatesms.core.notifications.DiscreetVaultNotificationPreferencesStore
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.flowOf

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface VaultDiscreetNotificationEntryPoint {
    fun discreetVaultNotificationPreferencesStore(): DiscreetVaultNotificationPreferencesStore

    fun smsNotificationDispatcher(): SmsNotificationDispatcher
}

internal data class DiscreetVaultNotificationControls(
    val store: DiscreetVaultNotificationPreferencesStore?,
    val preferences: DiscreetVaultNotificationPreferences,
    val clearNotificationAction: () -> Unit,
)

@Composable
internal fun rememberDiscreetVaultNotificationControls(
    discreetVaultNotificationStore: DiscreetVaultNotificationPreferencesStore?,
    onClearDiscreetVaultNotification: (() -> Unit)?,
): DiscreetVaultNotificationControls {
    val context = LocalContext.current
    val discreetEntryPoint =
        remember(context) {
            runCatching {
                EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    VaultDiscreetNotificationEntryPoint::class.java,
                )
            }.getOrNull()
        }
    val effectiveDiscreetStore =
        discreetVaultNotificationStore ?: discreetEntryPoint?.discreetVaultNotificationPreferencesStore()
    val discreetPreferencesFlow =
        remember(effectiveDiscreetStore) {
            effectiveDiscreetStore?.observePreferences() ?: flowOf(DiscreetVaultNotificationPreferences())
        }
    val discreetPreferences by discreetPreferencesFlow.collectAsStateWithLifecycle(
        initialValue = DiscreetVaultNotificationPreferences(),
    )
    val clearDiscreetNotificationAction: () -> Unit =
        remember(context, onClearDiscreetVaultNotification, discreetEntryPoint) {
            {
                when {
                    onClearDiscreetVaultNotification != null -> onClearDiscreetVaultNotification()
                    discreetEntryPoint != null ->
                        discreetEntryPoint.smsNotificationDispatcher().clearDiscreetVaultNotification()
                    else -> {
                        runCatching {
                            context
                                .getSystemService(NotificationManager::class.java)
                                ?.cancel(NotificationActionContract.DISCREET_VAULT_NOTIFICATION_ID)
                        }
                    }
                }
            }
        }
    return DiscreetVaultNotificationControls(
        store = effectiveDiscreetStore,
        preferences = discreetPreferences,
        clearNotificationAction = clearDiscreetNotificationAction,
    )
}

@Suppress("LongParameterList")
internal fun toggleDiscreetVaultNotifications(
    enabled: Boolean,
    store: DiscreetVaultNotificationPreferencesStore?,
    clearDiscreetNotificationAction: () -> Unit,
    scope: CoroutineScope,
    feedback: VaultRouteFeedbackCoordinator,
    enabledStatusMsg: String,
    disabledStatusMsg: String,
    unavailableErrorMsg: String,
    saveErrorMsg: String,
    retryLabel: String,
) {
    if (store == null) {
        feedback.showErrorFeedback(message = unavailableErrorMsg)
        return
    }
    launchGuardedVaultMutation(
        scope = scope,
        feedback = feedback,
        errorMessage = saveErrorMsg,
        retryLabel = retryLabel,
        mutation = { store.setEnabled(enabled) },
        onSuccess = {
            if (!enabled) {
                clearDiscreetNotificationAction()
            }
            feedback.showTransientFeedback(
                if (enabled) enabledStatusMsg else disabledStatusMsg,
            )
        },
    )
}

@Suppress("LongParameterList")
internal fun saveDiscreetVaultNotificationLabel(
    label: String,
    store: DiscreetVaultNotificationPreferencesStore?,
    scope: CoroutineScope,
    feedback: VaultRouteFeedbackCoordinator,
    savedStatusMsg: String,
    unavailableErrorMsg: String,
    saveErrorMsg: String,
    retryLabel: String,
) {
    if (store == null) {
        feedback.showErrorFeedback(message = unavailableErrorMsg)
        return
    }
    launchGuardedVaultMutation(
        scope = scope,
        feedback = feedback,
        errorMessage = saveErrorMsg,
        retryLabel = retryLabel,
        mutation = { store.setCustomLabel(label) },
        onSuccess = {
            feedback.showTransientFeedback(savedStatusMsg)
        },
    )
}
