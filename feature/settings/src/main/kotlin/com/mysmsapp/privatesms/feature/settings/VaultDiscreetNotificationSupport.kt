package com.mysmsapp.privatesms.feature.settings

import android.app.NotificationManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsToggleRow
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.notifications.DiscreetVaultNotificationLabelSanitizer
import com.mysmsapp.privatesms.core.notifications.DiscreetVaultNotificationPreferences
import com.mysmsapp.privatesms.core.notifications.DiscreetVaultNotificationPreferencesStore
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface VaultDiscreetNotificationEntryPoint {
    fun discreetVaultNotificationPreferencesStore(): DiscreetVaultNotificationPreferencesStore

    fun smsNotificationDispatcher(): SmsNotificationDispatcher
}

internal data class DiscreetVaultNotificationControls(
    val store: DiscreetVaultNotificationPreferencesStore?,
    val preferences: DiscreetVaultNotificationPreferences,
    val clearNotificationAction: suspend () -> Unit,
)

@Composable
internal fun rememberDiscreetVaultNotificationControls(
    discreetVaultNotificationStore: DiscreetVaultNotificationPreferencesStore?,
    onClearDiscreetVaultNotification: (() -> Unit)?,
    destination: VaultSettingsDestination,
    vaultSessionMode: VaultSessionMode,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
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
    val canObserveDiscreetPreferences =
        destination == VaultSettingsDestination.PRIVATE_VAULT &&
            vaultSessionMode == VaultSessionMode.UNLOCKED_REAL
    val discreetPreferencesFlow =
        remember(effectiveDiscreetStore, canObserveDiscreetPreferences) {
            if (canObserveDiscreetPreferences) {
                effectiveDiscreetStore?.observePreferences() ?: flowOf(DiscreetVaultNotificationPreferences())
            } else {
                flowOf(DiscreetVaultNotificationPreferences())
            }
        }
    val observedDiscreetPreferences by discreetPreferencesFlow.collectAsStateWithLifecycle(
        initialValue = DiscreetVaultNotificationPreferences(),
    )
    val discreetPreferences =
        if (canObserveDiscreetPreferences) {
            observedDiscreetPreferences
        } else {
            DiscreetVaultNotificationPreferences()
        }
    val clearDiscreetNotificationAction: suspend () -> Unit =
        remember(context, onClearDiscreetVaultNotification, discreetEntryPoint, ioDispatcher) {
            {
                if (onClearDiscreetVaultNotification != null) {
                    onClearDiscreetVaultNotification()
                } else {
                    withContext(ioDispatcher) {
                        runVaultGuarded {
                            if (discreetEntryPoint != null) {
                                discreetEntryPoint.smsNotificationDispatcher().clearDiscreetVaultNotification()
                            } else {
                                context
                                    .getSystemService(NotificationManager::class.java)
                                    ?.cancel(NotificationActionContract.DISCREET_VAULT_NOTIFICATION_ID)
                            }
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

@Composable
@Suppress("LongParameterList")
internal fun DiscreetVaultNotificationsCard(
    enabled: Boolean,
    savedCustomLabel: String,
    onToggleEnabled: (Boolean) -> Unit,
    onSaveCustomLabel: (String) -> Unit,
    onUserInteraction: () -> Unit = {},
    draftLabel: String? = null,
    onDraftLabelChange: ((String) -> Unit)? = null,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    val maxLabelLength = DiscreetVaultNotificationLabelSanitizer.MAX_LABEL_LENGTH
    var internalDraftLabel by rememberSaveable(savedCustomLabel) { mutableStateOf(savedCustomLabel) }
    val effectiveDraftLabel = draftLabel ?: internalDraftLabel
    val isAtMaxLength = effectiveDraftLabel.length >= maxLabelLength
    val hasUnsavedChanges =
        DiscreetVaultNotificationLabelSanitizer.sanitize(effectiveDraftLabel) !=
            DiscreetVaultNotificationLabelSanitizer.sanitize(savedCustomLabel)
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = extended.surfaceLowest,
        border = BorderStroke(1.dp, extended.cardBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("vault_discreet_alerts_card"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PrivateSmsToggleRow(
                title = stringResource(R.string.vault_discreet_alerts_toggle_title),
                subtitle = stringResource(R.string.vault_discreet_alerts_toggle_subtitle),
                checked = enabled,
                onCheckedChange = onToggleEnabled,
                modifier = Modifier.testTag("vault_discreet_alerts_switch"),
            )
            if (enabled) {
                val guidanceText = stringResource(R.string.vault_discreet_alerts_label_guidance)
                val counterText =
                    stringResource(
                        R.string.vault_discreet_alerts_label_counter_format,
                        effectiveDraftLabel.length,
                        maxLabelLength,
                    )
                val supportingText =
                    if (isAtMaxLength) {
                        val maxLengthReachedText =
                            stringResource(
                                R.string.vault_discreet_alerts_label_max_length_reached,
                                maxLabelLength,
                            )
                        stringResource(
                            R.string.vault_discreet_alerts_label_supporting_max_format,
                            guidanceText,
                            maxLengthReachedText,
                            counterText,
                        )
                    } else {
                        stringResource(
                            R.string.vault_discreet_alerts_label_supporting_format,
                            guidanceText,
                            counterText,
                        )
                    }
                val supportingTextModifier =
                    Modifier
                        .testTag("vault_discreet_alerts_label_supporting")
                        .let { base ->
                            if (isAtMaxLength) {
                                base.semantics { liveRegion = LiveRegionMode.Polite }
                            } else {
                                base
                            }
                        }
                PrivateSmsLabeledTextField(
                    value = effectiveDraftLabel,
                    onValueChange = { updated ->
                        onUserInteraction()
                        val clipped = updated.take(maxLabelLength)
                        if (onDraftLabelChange != null) {
                            onDraftLabelChange(clipped)
                        } else {
                            internalDraftLabel = clipped
                        }
                    },
                    label = stringResource(R.string.vault_discreet_alerts_label_field_label),
                    placeholder = stringResource(R.string.vault_discreet_alerts_label_placeholder),
                    supportingText = supportingText,
                    supportingTextModifier = supportingTextModifier,
                    supportingTextStyle = MaterialTheme.typography.bodySmall,
                    singleLine = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("vault_discreet_alerts_label_input"),
                )
                OutlinedButton(
                    onClick = { onSaveCustomLabel(effectiveDraftLabel) },
                    enabled = hasUnsavedChanges,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("vault_discreet_alerts_label_save_button"),
                    shape = CircleShape,
                ) {
                    Text(
                        text = stringResource(R.string.vault_discreet_alerts_label_save_cta),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Suppress("LongParameterList")
internal fun toggleDiscreetVaultNotifications(
    enabled: Boolean,
    store: DiscreetVaultNotificationPreferencesStore?,
    clearDiscreetNotificationAction: suspend () -> Unit,
    scope: CoroutineScope,
    feedback: VaultRouteFeedbackCoordinator,
    enabledStatusMsg: String,
    disabledStatusMsg: String,
    unavailableErrorMsg: String,
    saveErrorMsg: String,
    retryLabel: String,
    isUnlocked: () -> Boolean,
) {
    if (!isUnlocked()) {
        return
    }
    if (store == null) {
        feedback.showErrorFeedback(message = unavailableErrorMsg)
        return
    }
    launchGuardedVaultMutation(
        scope = scope,
        feedback = feedback,
        errorMessage = saveErrorMsg,
        retryLabel = retryLabel,
        precondition = isUnlocked,
        mutation = { store.setEnabled(enabled) },
        onSuccess = {
            if (!enabled) {
                scope.launch {
                    runVaultGuarded {
                        clearDiscreetNotificationAction()
                    }
                }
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
    isUnlocked: () -> Boolean,
) {
    if (!isUnlocked()) {
        return
    }
    if (store == null) {
        feedback.showErrorFeedback(message = unavailableErrorMsg)
        return
    }
    launchGuardedVaultMutation(
        scope = scope,
        feedback = feedback,
        errorMessage = saveErrorMsg,
        retryLabel = retryLabel,
        precondition = isUnlocked,
        mutation = { store.setCustomLabel(label) },
        onSuccess = {
            feedback.showTransientFeedback(savedStatusMsg)
        },
    )
}
