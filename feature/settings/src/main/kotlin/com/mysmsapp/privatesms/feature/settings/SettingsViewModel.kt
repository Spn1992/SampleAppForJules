package com.mysmsapp.privatesms.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.designsystem.component.UnlockChecklistPhase
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.SmsPersistenceCapability
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUiState(
    val appName: String = AppBrandConfig.DEFAULT_APP_NAME,
    val packageName: String = AppBrandConfig.DEFAULT_APPLICATION_ID,
    val isSmsPersistenceEnabled: Boolean = SmsPersistenceCapability.IS_ENABLED,
    val isSmsRoleHeld: Boolean = false,
    val isNotificationsGranted: Boolean = false,
    val installSource: InstallSourceClassification,
    val selectedOemSkin: OemSkin = OemSkin.PIXEL,
    val isOemGuideExpanded: Boolean = false,
    val showRestrictedUnlockGuide: Boolean = false,
    val hasTriggeredRecoveryRolePrompt: Boolean = false,
    val awaitingReturnFromAppInfo: Boolean = false,
    val unlockPhase: UnlockChecklistPhase = UnlockChecklistPhase.ALLOW_RESTRICTED_SETTINGS,
    val statusAnnouncement: String? = null,
    val sortingState: InboxSortingState = InboxSortingState.BlockedUntilOnboardingComplete,
)

sealed interface SettingsEffect {
    data object LaunchSmsRoleRequest : SettingsEffect
    data object OpenAppInfoSettings : SettingsEffect
    data object OpenDefaultAppsSettings : SettingsEffect
}

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val installSourceDetector: InstallSourceDetector,
    private val smsRoleController: SmsRoleController,
    private val backgroundInboxSorter: BackgroundInboxSorter,
) : ViewModel() {

    private val initialSource = installSourceDetector.classifyInstallSource()
    private val initialSkin = installSourceDetector.detectOemSkin()
    private val initialPersistenceEnabled = smsRoleController.isSmsPersistenceEnabled
    private val initialRoleHeld = smsRoleController.isSmsRoleHeld()

    private val _uiState = MutableStateFlow(
        SettingsUiState(
            appName = AppBrandConfig.DEFAULT_APP_NAME,
            packageName = smsRoleController.packageName,
            isSmsPersistenceEnabled = initialPersistenceEnabled,
            isSmsRoleHeld = initialRoleHeld,
            isNotificationsGranted = smsRoleController.isNotificationsPermissionGranted(),
            installSource = initialSource,
            selectedOemSkin = initialSkin,
            isOemGuideExpanded = initialSkin != OemSkin.PIXEL,
            sortingState = backgroundInboxSorter.sortingState.value,
        ),
    )
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    private val _effects = Channel<SettingsEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    init {
        backgroundInboxSorter.syncAuthorizationState()
        viewModelScope.launch {
            backgroundInboxSorter.sortingState.collect { sortState ->
                _uiState.update { it.copy(sortingState = sortState) }
            }
        }
    }

    fun onOpenDefaultAppsSettingsClicked() {
        _uiState.update {
            it.copy(
                statusAnnouncement = "Opening Default Apps Settings to restore your stock SMS app.",
            )
        }
        _effects.trySend(SettingsEffect.OpenDefaultAppsSettings)
    }

    /**
     * Triggered from Settings or the lost-role recovery flow: requests `RoleManager.ROLE_SMS`
     * first (`Requirement 3` & `Requirement 7`) before showing App Info unlock steps if guarded.
     * Fail-closed when `isSmsPersistenceEnabled` is `false`.
     */
    fun onRestoreDefaultSmsClicked() {
        if (!smsRoleController.isSmsPersistenceEnabled) {
            _uiState.update {
                it.copy(
                    statusAnnouncement = "Default SMS takeover is paused in Safe Preview mode.",
                )
            }
            return
        }
        if (smsRoleController.isSmsRoleHeld()) {
            onForegroundResume()
            return
        }
        _uiState.update {
            it.copy(
                hasTriggeredRecoveryRolePrompt = true,
                statusAnnouncement = "Requesting default SMS access.",
            )
        }
        _effects.trySend(SettingsEffect.LaunchSmsRoleRequest)
    }

    fun onSmsRoleRequestResult() {
        val roleHeld = smsRoleController.isSmsRoleHeld()
        backgroundInboxSorter.syncAuthorizationState()
        if (roleHeld) {
            _uiState.update {
                it.copy(
                    isSmsRoleHeld = true,
                    showRestrictedUnlockGuide = false,
                    awaitingReturnFromAppInfo = false,
                    statusAnnouncement = "Default SMS access restored. Background inbox sorting resumed.",
                )
            }
            return
        }

        val refreshedSource = installSourceDetector.classifyInstallSource()
        _uiState.update {
            it.copy(
                installSource = refreshedSource,
                isSmsRoleHeld = false,
                showRestrictedUnlockGuide = refreshedSource.isRestrictedSettingsGuarded,
                unlockPhase = UnlockChecklistPhase.ALLOW_RESTRICTED_SETTINGS,
                awaitingReturnFromAppInfo = false,
                statusAnnouncement = if (refreshedSource.isRestrictedSettingsGuarded) {
                    "Android restricted settings blocked the SMS role request. Unlock restricted settings in App Info below."
                } else {
                    "Default SMS role was not granted. Tap Restore Default SMS to try again."
                },
            )
        }
    }

    fun onOpenAppInfoClicked() {
        if (!_uiState.value.hasTriggeredRecoveryRolePrompt) {
            onRestoreDefaultSmsClicked()
            return
        }
        _uiState.update {
            it.copy(
                awaitingReturnFromAppInfo = true,
                statusAnnouncement = "Opening App Info. Enable Allow restricted settings and return here.",
            )
        }
        _effects.trySend(SettingsEffect.OpenAppInfoSettings)
    }

    fun onForegroundResume() {
        val roleHeld = smsRoleController.isSmsRoleHeld()
        val notifGranted = smsRoleController.isNotificationsPermissionGranted()
        backgroundInboxSorter.syncAuthorizationState()

        if (roleHeld) {
            _uiState.update {
                it.copy(
                    isSmsRoleHeld = true,
                    isNotificationsGranted = notifGranted,
                    showRestrictedUnlockGuide = false,
                    awaitingReturnFromAppInfo = false,
                )
            }
            return
        }

        val snapshot = _uiState.value
        _uiState.update {
            it.copy(
                isSmsRoleHeld = false,
                isNotificationsGranted = notifGranted,
            )
        }

        if (
            smsRoleController.isSmsPersistenceEnabled &&
            snapshot.showRestrictedUnlockGuide &&
            snapshot.awaitingReturnFromAppInfo
        ) {
            _uiState.update {
                it.copy(
                    awaitingReturnFromAppInfo = false,
                    unlockPhase = UnlockChecklistPhase.SET_DEFAULT_SMS_ROLE,
                    statusAnnouncement = "Returned from App Info. Confirm default SMS role.",
                )
            }
            _effects.trySend(SettingsEffect.LaunchSmsRoleRequest)
        }
    }

    fun onManualRetryRoleClicked() {
        if (!smsRoleController.isSmsPersistenceEnabled) {
            return
        }
        if (smsRoleController.isSmsRoleHeld()) {
            onForegroundResume()
            return
        }
        _uiState.update {
            it.copy(
                unlockPhase = UnlockChecklistPhase.SET_DEFAULT_SMS_ROLE,
                awaitingReturnFromAppInfo = false,
                statusAnnouncement = "Retrying default SMS prompt.",
            )
        }
        _effects.trySend(SettingsEffect.LaunchSmsRoleRequest)
    }

    fun onToggleOemGuide() {
        _uiState.update { it.copy(isOemGuideExpanded = !it.isOemGuideExpanded) }
    }

    fun onSelectOemSkin(skin: OemSkin) {
        _uiState.update {
            it.copy(
                selectedOemSkin = skin,
                isOemGuideExpanded = true,
            )
        }
    }

    fun buildRequestSmsRoleIntent() = smsRoleController.createRequestSmsRoleIntent()

    fun buildAppInfoSettingsIntent() = smsRoleController.createAppInfoSettingsIntent()

    fun buildDefaultAppsSettingsIntent() = smsRoleController.createDefaultAppsSettingsIntent()
}
