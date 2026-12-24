package com.mysmsapp.privatesms.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.database.RetentionPreferencesStore
import com.mysmsapp.privatesms.core.model.RecycleBinRetentionWindow
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface VaultRecycleBinRetentionEntryPoint {
    fun retentionPreferencesStore(): RetentionPreferencesStore
}

internal data class RecycleBinRetentionControls(
    val store: RetentionPreferencesStore?,
    val selectedWindow: RecycleBinRetentionWindow,
)

@Composable
internal fun rememberRecycleBinRetentionControls(retentionPreferencesStore: RetentionPreferencesStore?): RecycleBinRetentionControls {
    val context = LocalContext.current
    val retentionEntryPoint =
        remember(context) {
            runCatching {
                EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    VaultRecycleBinRetentionEntryPoint::class.java,
                )
            }.getOrNull()
        }
    val effectiveStore = retentionPreferencesStore ?: retentionEntryPoint?.retentionPreferencesStore()
    val windowFlow =
        remember(effectiveStore) {
            effectiveStore
                ?.observePreferences()
                ?.map { it.recycleBin }
                ?.distinctUntilChanged()
                ?: flowOf(RecycleBinRetentionWindow.DAYS_30)
        }
    val selectedWindow by windowFlow.collectAsStateWithLifecycle(
        initialValue = RecycleBinRetentionWindow.DAYS_30,
    )
    return RecycleBinRetentionControls(
        store = effectiveStore,
        selectedWindow = selectedWindow,
    )
}

@Suppress("LongParameterList")
internal fun buildRecycleBinRetentionSelectionCallback(
    store: RetentionPreferencesStore?,
    scope: CoroutineScope,
    feedback: VaultRouteFeedbackCoordinator,
    formatUpdatedStatusMessage: (RecycleBinRetentionWindow) -> String,
    saveErrorMessage: String,
    retryLabel: String,
    onUserInteraction: () -> Unit,
): ((RecycleBinRetentionWindow) -> Unit)? {
    if (store == null) return null
    return { selectedWindow ->
        onUserInteraction()
        updateRecycleBinRetentionWindow(
            window = selectedWindow,
            store = store,
            scope = scope,
            feedback = feedback,
            updatedStatusMessage = formatUpdatedStatusMessage(selectedWindow),
            saveErrorMessage = saveErrorMessage,
            retryLabel = retryLabel,
        )
    }
}

@Suppress("LongParameterList")
internal fun updateRecycleBinRetentionWindow(
    window: RecycleBinRetentionWindow,
    store: RetentionPreferencesStore,
    scope: CoroutineScope,
    feedback: VaultRouteFeedbackCoordinator,
    updatedStatusMessage: String,
    saveErrorMessage: String,
    retryLabel: String,
) {
    launchGuardedVaultMutation(
        scope = scope,
        feedback = feedback,
        errorMessage = saveErrorMessage,
        retryLabel = retryLabel,
        mutation = { store.setRecycleBinRetention(window) },
        onSuccess = {
            feedback.showTransientFeedback(updatedStatusMessage)
        },
    )
}
