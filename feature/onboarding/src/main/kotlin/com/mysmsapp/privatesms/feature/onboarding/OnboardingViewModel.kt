package com.mysmsapp.privatesms.feature.onboarding

import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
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

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val installSourceDetector: InstallSourceDetector,
    private val smsRoleController: SmsRoleController,
    private val onboardingStateStore: OnboardingStateStore,
    private val backgroundInboxSorter: BackgroundInboxSorter,
) : ViewModel() {

    private val initialInstallSource = installSourceDetector.classifyInstallSource()
    private val initialOemSkin = installSourceDetector.detectOemSkin()
    private val initialPersistenceEnabled = smsRoleController.isSmsPersistenceEnabled
    private val initialRoleHeld = smsRoleController.isSmsRoleHeld()
    private val initialNotifGranted = smsRoleController.isNotificationsPermissionGranted()

    private val _uiState = MutableStateFlow(
        OnboardingUiState(
            appName = AppBrandConfig.DEFAULT_APP_NAME,
            step = when {
                onboardingStateStore.isOnboardingCompletedSync() -> OnboardingStep.COMPLETED
                initialPersistenceEnabled && initialRoleHeld -> OnboardingStep.NOTIFICATIONS
                else -> OnboardingStep.EXPLANATION
            },
            installSource = initialInstallSource,
            selectedOemSkin = initialOemSkin,
            isOemGuideExpanded = initialOemSkin != OemSkin.PIXEL,
            isSmsPersistenceEnabled = initialPersistenceEnabled,
            isSmsRoleHeld = initialRoleHeld,
            isNotificationsGranted = initialNotifGranted,
            requiresRuntimeNotificationPrompt =
                smsRoleController.sdkInt >= Build.VERSION_CODES.TIRAMISU && !initialNotifGranted,
            sortingState = backgroundInboxSorter.sortingState.value,
        ),
    )
    val uiState: StateFlow<OnboardingUiState> = _uiState.asStateFlow()

    private val _effects = Channel<OnboardingEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    init {
        viewModelScope.launch {
            backgroundInboxSorter.sortingState.collect { sortState ->
                _uiState.update { it.copy(sortingState = sortState) }
            }
        }
    }

    /**
     * Advances onboarding in Safe Preview mode while `isSmsPersistenceEnabled` is `false`.
     * Blocks progression if `ROLE_SMS` is still held on a legacy install until handed off.
     */
    fun onContinueInSafePreviewClicked() {
        val roleHeld = smsRoleController.isSmsRoleHeld()
        if (roleHeld && !smsRoleController.isSmsPersistenceEnabled) {
            _uiState.update {
                it.copy(
                    isSmsRoleHeld = true,
                    statusAnnouncement = "Switch back to your stock SMS app in Default Apps Settings before continuing.",
                )
            }
            _effects.trySend(OnboardingEffect.OpenDefaultAppsSettings)
            return
        }
        val notifGranted = smsRoleController.isNotificationsPermissionGranted()
        _uiState.update {
            it.copy(
                isSmsRoleHeld = roleHeld,
                isNotificationsGranted = notifGranted,
                requiresRuntimeNotificationPrompt =
                    smsRoleController.sdkInt >= Build.VERSION_CODES.TIRAMISU && !notifGranted,
                step = OnboardingStep.NOTIFICATIONS,
                awaitingReturnFromAppInfo = false,
                statusAnnouncement = "Safe Preview ready. Your stock SMS app stays active.",
            )
        }
    }

    fun onOpenDefaultAppsSettingsClicked() {
        _uiState.update {
            it.copy(
                statusAnnouncement = "Opening Default Apps Settings so you can restore your stock SMS app.",
            )
        }
        _effects.trySend(OnboardingEffect.OpenDefaultAppsSettings)
    }

    fun onCheckRoleStatusInSettingsClicked() {
        val roleHeld = smsRoleController.isSmsRoleHeld()
        _uiState.update {
            it.copy(isSmsRoleHeld = roleHeld)
        }
        _effects.trySend(OnboardingEffect.OpenSettingsScreen)
    }

    /**
     * Triggered from the Explanation screen (`Requirement 3`): always launches
     * `RoleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)` BEFORE ever deep-linking
     * to App Info so Android records `ECM_STATE_GUARDED_AND_ACKNOWLEDGED`.
     * Fail-closed when `isSmsPersistenceEnabled` is `false`.
     */
    fun onRequestInitialSmsRoleClicked() {
        if (!smsRoleController.isSmsPersistenceEnabled) {
            onContinueInSafePreviewClicked()
            return
        }
        if (smsRoleController.isSmsRoleHeld()) {
            advanceAfterSmsRoleGranted()
            return
        }
        _uiState.update { current ->
            current.copy(
                step = OnboardingStep.ROLE_TRIGGER,
                hasTriggeredInitialRolePrompt = true,
                statusAnnouncement = "Opening Android default SMS prompt.",
            )
        }
        _effects.trySend(OnboardingEffect.LaunchSmsRoleRequest)
    }

    /**
     * Handles return from `RoleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)` (`Requirement 4`).
     */
    fun onSmsRoleRequestResult() {
        val roleHeld = smsRoleController.isSmsRoleHeld()
        if (roleHeld) {
            advanceAfterSmsRoleGranted()
            return
        }

        val refreshedSource = installSourceDetector.classifyInstallSource()
        _uiState.update { current ->
            if (refreshedSource.isRestrictedSettingsGuarded) {
                val returnedFromFinalAttempt = current.step == OnboardingStep.FINAL_GRANT
                current.copy(
                    installSource = refreshedSource,
                    isSmsRoleHeld = false,
                    step = OnboardingStep.APP_INFO_UNLOCK,
                    awaitingReturnFromAppInfo = false,
                    statusAnnouncement = if (returnedFromFinalAttempt) {
                        "Restricted settings are still blocked. Open App Info, enable Allow restricted settings from the menu, then return here."
                    } else {
                        "Android blocked the first prompt. Follow the 3 steps below to unlock restricted settings in App Info."
                    },
                )
            } else {
                current.copy(
                    installSource = refreshedSource,
                    isSmsRoleHeld = false,
                    step = OnboardingStep.EXPLANATION,
                    awaitingReturnFromAppInfo = false,
                    statusAnnouncement = "${current.appName} must be set as your default SMS app to organize messages offline. Tap below to try again.",
                )
            }
        }
    }

    /**
     * Deep-links to `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` ONLY after the initial
     * `RoleManager.ROLE_SMS` prompt has been triggered (`Requirement 3` & `Requirement 5`).
     */
    fun onOpenAppInfoClicked() {
        val current = _uiState.value
        if (!current.hasTriggeredInitialRolePrompt) {
            onRequestInitialSmsRoleClicked()
            return
        }
        _uiState.update {
            it.copy(
                awaitingReturnFromAppInfo = true,
                statusAnnouncement = "Opening App Info for ${it.appName}. Enable Allow restricted settings, then come back.",
            )
        }
        _effects.trySend(OnboardingEffect.OpenAppInfoSettings)
    }

    /**
     * Invoked by `LifecycleResumeEffect` whenever the onboarding screen returns to the foreground
     * (`Requirement 6`).
     */
    fun onForegroundResume() {
        val roleHeld = smsRoleController.isSmsRoleHeld()
        val notifGranted = smsRoleController.isNotificationsPermissionGranted()

        if (!smsRoleController.isSmsPersistenceEnabled) {
            _uiState.update { current ->
                val justHandedOff = current.isSmsRoleHeld && !roleHeld
                current.copy(
                    isSmsRoleHeld = roleHeld,
                    isNotificationsGranted = notifGranted,
                    requiresRuntimeNotificationPrompt =
                        smsRoleController.sdkInt >= Build.VERSION_CODES.TIRAMISU && !notifGranted,
                    statusAnnouncement = if (justHandedOff) {
                        "Stock SMS app restored. Continue in Safe Preview below."
                    } else {
                        current.statusAnnouncement
                    },
                )
            }
            return
        }

        if (roleHeld) {
            val currentStep = _uiState.value.step
            if (currentStep != OnboardingStep.NOTIFICATIONS &&
                currentStep != OnboardingStep.COMPLETED
            ) {
                advanceAfterSmsRoleGranted()
            } else {
                _uiState.update {
                    it.copy(
                        isSmsRoleHeld = true,
                        isNotificationsGranted = notifGranted,
                        requiresRuntimeNotificationPrompt =
                            smsRoleController.sdkInt >= Build.VERSION_CODES.TIRAMISU && !notifGranted,
                    )
                }
            }
            return
        }

        val snapshot = _uiState.value
        if (snapshot.step == OnboardingStep.APP_INFO_UNLOCK && snapshot.awaitingReturnFromAppInfo) {
            _uiState.update {
                it.copy(
                    step = OnboardingStep.FINAL_GRANT,
                    awaitingReturnFromAppInfo = false,
                    statusAnnouncement = "Welcome back. Confirm ${it.appName} as your default SMS app.",
                )
            }
            _effects.trySend(OnboardingEffect.LaunchSmsRoleRequest)
        }
    }

    /**
     * Manual one-tap retry button ("I enabled it, try again") if the user enabled restricted
     * settings via Recents or returned early (`Requirement 6` & `Constraint 5`).
     */
    fun onManualRetryRoleClicked() {
        if (!smsRoleController.isSmsPersistenceEnabled) {
            return
        }
        if (smsRoleController.isSmsRoleHeld()) {
            advanceAfterSmsRoleGranted()
            return
        }
        _uiState.update {
            it.copy(
                step = OnboardingStep.FINAL_GRANT,
                awaitingReturnFromAppInfo = false,
                statusAnnouncement = "Checking default SMS permission.",
            )
        }
        _effects.trySend(OnboardingEffect.LaunchSmsRoleRequest)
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

    fun onBackFromUnlockClicked() {
        _uiState.update {
            it.copy(
                step = OnboardingStep.EXPLANATION,
                awaitingReturnFromAppInfo = false,
                statusAnnouncement = null,
            )
        }
    }

    fun onPrimaryNotificationsActionClicked() {
        val notifGranted = smsRoleController.isNotificationsPermissionGranted()
        if (smsRoleController.sdkInt >= Build.VERSION_CODES.TIRAMISU && !notifGranted) {
            _effects.trySend(OnboardingEffect.RequestNotificationsPermission)
        } else {
            completeOnboardingAndStartInboxSorting()
        }
    }

    fun onNotificationsPermissionResult(granted: Boolean) {
        _uiState.update {
            it.copy(
                isNotificationsGranted = granted,
                requiresRuntimeNotificationPrompt = false,
            )
        }
        completeOnboardingAndStartInboxSorting()
    }

    fun onSkipNotificationsClicked() {
        completeOnboardingAndStartInboxSorting()
    }

    private fun advanceAfterSmsRoleGranted() {
        val notifGranted = smsRoleController.isNotificationsPermissionGranted()
        _uiState.update {
            it.copy(
                isSmsRoleHeld = true,
                isNotificationsGranted = notifGranted,
                requiresRuntimeNotificationPrompt =
                    smsRoleController.sdkInt >= Build.VERSION_CODES.TIRAMISU && !notifGranted,
                step = OnboardingStep.NOTIFICATIONS,
                awaitingReturnFromAppInfo = false,
                statusAnnouncement = "Default SMS access granted.",
            )
        }
    }

    private fun completeOnboardingAndStartInboxSorting() {
        if (!smsRoleController.isSmsPersistenceEnabled) {
            if (smsRoleController.isSmsRoleHeld()) {
                _uiState.update {
                    it.copy(
                        step = OnboardingStep.EXPLANATION,
                        isSmsRoleHeld = true,
                        statusAnnouncement = "Switch back to your stock SMS app in Default Apps Settings before continuing.",
                    )
                }
                return
            }
            viewModelScope.launch {
                onboardingStateStore.markOnboardingCompleted()
                backgroundInboxSorter.syncAuthorizationState()
                _uiState.update {
                    it.copy(
                        step = OnboardingStep.COMPLETED,
                        isSmsRoleHeld = false,
                        sortingState = backgroundInboxSorter.sortingState.value,
                        statusAnnouncement = "Safe Preview setup complete.",
                    )
                }
                _effects.trySend(OnboardingEffect.NavigateToInbox)
            }
            return
        }

        if (!smsRoleController.isSmsRoleHeld()) {
            onSmsRoleRequestResult()
            return
        }
        viewModelScope.launch {
            onboardingStateStore.markOnboardingCompleted()
            backgroundInboxSorter.startInitialSortIfAuthorized()
            _uiState.update {
                it.copy(
                    step = OnboardingStep.COMPLETED,
                    isSmsRoleHeld = true,
                    sortingState = backgroundInboxSorter.sortingState.value,
                    statusAnnouncement = "Setup complete. Organizing your inbox offline.",
                )
            }
            _effects.trySend(OnboardingEffect.NavigateToInbox)
        }
    }

    fun buildRequestSmsRoleIntent() = smsRoleController.createRequestSmsRoleIntent()

    fun buildAppInfoSettingsIntent() = smsRoleController.createAppInfoSettingsIntent()

    fun buildDefaultAppsSettingsIntent() = smsRoleController.createDefaultAppsSettingsIntent()
}
