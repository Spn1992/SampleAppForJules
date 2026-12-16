package com.mysmsapp.privatesms.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.database.SwipeGesturePreferencesStore
import com.mysmsapp.privatesms.core.designsystem.component.UnlockChecklistPhase
import com.mysmsapp.privatesms.core.designsystem.theme.InMemoryThemePreferenceStore
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreferenceStore
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SettingsUiState(
    val appName: String = AppBrandConfig.DEFAULT_APP_NAME,
    val packageName: String = AppBrandConfig.DEFAULT_APPLICATION_ID,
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
    val leftSwipeAction: InboxSwipeAction = InboxSwipeAction.DEFAULT_LEFT,
    val rightSwipeAction: InboxSwipeAction = InboxSwipeAction.DEFAULT_RIGHT,
    val themePreference: ThemePreference = ThemePreference.SYSTEM,
    val dynamicColor: Boolean = false,
    val distributionFlavor: DistributionFlavor = DistributionFlavor.OFFLINE,
)

sealed interface SettingsEffect {
    data object LaunchSmsRoleRequest : SettingsEffect

    data object OpenAppInfoSettings : SettingsEffect
}

@HiltViewModel
@Suppress("TooManyFunctions")
class SettingsViewModel private constructor(
    private val installSourceDetector: InstallSourceDetector,
    private val smsRoleController: SmsRoleController,
    private val backgroundInboxSorter: BackgroundInboxSorter,
    private val themePreferenceStore: ThemePreferenceStore,
    private val swipeGesturePreferencesStore: SwipeGesturePreferencesStore?,
    private val distributionFlavor: DistributionFlavor,
) : ViewModel() {
    @Inject
    constructor(
        installSourceDetector: InstallSourceDetector,
        smsRoleController: SmsRoleController,
        backgroundInboxSorter: BackgroundInboxSorter,
        themePreferenceStore: ThemePreferenceStore,
        swipeGesturePreferencesStore: SwipeGesturePreferencesStore,
    ) : this(
        installSourceDetector = installSourceDetector,
        smsRoleController = smsRoleController,
        backgroundInboxSorter = backgroundInboxSorter,
        themePreferenceStore = themePreferenceStore,
        swipeGesturePreferencesStore = swipeGesturePreferencesStore,
        distributionFlavor = defaultDistributionFlavor(),
    )

    constructor(
        installSourceDetector: InstallSourceDetector,
        smsRoleController: SmsRoleController,
        backgroundInboxSorter: BackgroundInboxSorter,
        themePreferenceStore: ThemePreferenceStore,
    ) : this(
        installSourceDetector = installSourceDetector,
        smsRoleController = smsRoleController,
        backgroundInboxSorter = backgroundInboxSorter,
        themePreferenceStore = themePreferenceStore,
        swipeGesturePreferencesStore = null,
        distributionFlavor = defaultDistributionFlavor(),
    )

    constructor(
        installSourceDetector: InstallSourceDetector,
        smsRoleController: SmsRoleController,
        backgroundInboxSorter: BackgroundInboxSorter,
        swipeGesturePreferencesStore: SwipeGesturePreferencesStore,
    ) : this(
        installSourceDetector = installSourceDetector,
        smsRoleController = smsRoleController,
        backgroundInboxSorter = backgroundInboxSorter,
        themePreferenceStore = InMemoryThemePreferenceStore(),
        swipeGesturePreferencesStore = swipeGesturePreferencesStore,
        distributionFlavor = defaultDistributionFlavor(),
    )

    constructor(
        installSourceDetector: InstallSourceDetector,
        smsRoleController: SmsRoleController,
        backgroundInboxSorter: BackgroundInboxSorter,
        distributionFlavor: DistributionFlavor = defaultDistributionFlavor(),
    ) : this(
        installSourceDetector = installSourceDetector,
        smsRoleController = smsRoleController,
        backgroundInboxSorter = backgroundInboxSorter,
        themePreferenceStore = InMemoryThemePreferenceStore(),
        swipeGesturePreferencesStore = null,
        distributionFlavor = distributionFlavor,
    )

    private val initialSource = installSourceDetector.classifyInstallSource()
    private val initialSkin = installSourceDetector.detectOemSkin()
    private val initialRoleHeld = smsRoleController.isSmsRoleHeld()
    private val initialTheme = themePreferenceStore.currentThemeStateSync()

    private val _uiState =
        MutableStateFlow(
            SettingsUiState(
                appName = AppBrandConfig.DEFAULT_APP_NAME,
                packageName = smsRoleController.packageName,
                isSmsRoleHeld = initialRoleHeld,
                isNotificationsGranted = smsRoleController.isNotificationsPermissionGranted(),
                installSource = initialSource,
                selectedOemSkin = initialSkin,
                isOemGuideExpanded = initialSkin != OemSkin.PIXEL,
                sortingState = backgroundInboxSorter.sortingState.value,
                themePreference = initialTheme.themePreference,
                dynamicColor = initialTheme.dynamicColor,
                distributionFlavor = distributionFlavor,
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
        if (swipeGesturePreferencesStore != null) {
            viewModelScope.launch {
                swipeGesturePreferencesStore.observePreferences().collect { prefs ->
                    _uiState.update {
                        it.copy(
                            leftSwipeAction = prefs.leftSwipeAction,
                            rightSwipeAction = prefs.rightSwipeAction,
                        )
                    }
                }
            }
        }
        viewModelScope.launch {
            themePreferenceStore.themeState.collect { themeState ->
                _uiState.update {
                    it.copy(
                        themePreference = themeState.themePreference,
                        dynamicColor = themeState.dynamicColor,
                    )
                }
            }
        }
    }

    fun onSelectThemePreference(preference: ThemePreference) {
        _uiState.update { it.copy(themePreference = preference) }
        viewModelScope.launch {
            themePreferenceStore.setThemePreference(preference)
        }
    }

    fun onToggleDynamicColor(enabled: Boolean) {
        _uiState.update { it.copy(dynamicColor = enabled) }
        viewModelScope.launch {
            themePreferenceStore.setDynamicColor(enabled)
        }
    }

    /**
     * Triggered from Settings or the lost-role recovery flow: requests `RoleManager.ROLE_SMS`
     * first (`Requirement 3` & `Requirement 7`) before showing App Info unlock steps if guarded.
     */
    fun onRestoreDefaultSmsClicked() {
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
                statusAnnouncement =
                    if (refreshedSource.isRestrictedSettingsGuarded) {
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

        if (snapshot.showRestrictedUnlockGuide && snapshot.awaitingReturnFromAppInfo) {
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

    fun onSelectLeftSwipeAction(action: InboxSwipeAction) {
        _uiState.update {
            it.copy(
                leftSwipeAction = action,
                statusAnnouncement = "Left swipe set to ${action.label}.",
            )
        }
        viewModelScope.launch {
            swipeGesturePreferencesStore?.setLeftSwipeAction(action)
        }
    }

    fun onSelectRightSwipeAction(action: InboxSwipeAction) {
        _uiState.update {
            it.copy(
                rightSwipeAction = action,
                statusAnnouncement = "Right swipe set to ${action.label}.",
            )
        }
        viewModelScope.launch {
            swipeGesturePreferencesStore?.setRightSwipeAction(action)
        }
    }

    fun buildRequestSmsRoleIntent() = smsRoleController.createRequestSmsRoleIntent()

    fun buildAppInfoSettingsIntent() = smsRoleController.createAppInfoSettingsIntent()

    private companion object {
        fun defaultDistributionFlavor(): DistributionFlavor =
            if (BuildConfig.OFFLINE_ONLY) {
                DistributionFlavor.OFFLINE
            } else {
                DistributionFlavor.STANDARD
            }
    }
}
