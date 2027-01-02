package com.mysmsapp.privatesms.feature.onboarding

import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.FolderRetentionWindow
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Snapshot of optional Quick Setup preferences configured at the end of first-run onboarding.
 *
 * All defaults are strictly safe and offline-only:
 * - [otpRetentionWindow] defaults strictly to [OtpRetentionWindow.OFF].
 * - [promotionsRetentionWindow] defaults strictly to [FolderRetentionWindow.OFF].
 * - [defaultInboxTab] defaults to [InboxFilterTab.ALL_MESSAGES].
 */
data class OnboardingQuickSetupPreferences(
    val themePreference: ThemePreference = ThemePreference.SYSTEM,
    val defaultInboxTab: InboxFilterTab = InboxFilterTab.ALL_MESSAGES,
    val otpRetentionWindow: OtpRetentionWindow = OtpRetentionWindow.OFF,
    val promotionsRetentionWindow: FolderRetentionWindow = FolderRetentionWindow.OFF,
    val hideNotificationPreviews: Boolean = false,
    val wholeAppFlagSecureEnabled: Boolean = false,
    val hidePassbookBalances: Boolean = false,
)

/**
 * Decoupled preference facade allowing `:feature:onboarding` to read and write daily preferences
 * without depending on `:feature:settings`, `:feature:finance`, or `:core:database`.
 *
 * The production implementation is wired in `:app` via Hilt.
 */
interface OnboardingQuickSetupPreferencesStore {
    val preferences: Flow<OnboardingQuickSetupPreferences>

    suspend fun setThemePreference(preference: ThemePreference)

    suspend fun setDefaultInboxTab(tab: InboxFilterTab)

    suspend fun setOtpRetentionWindow(window: OtpRetentionWindow)

    suspend fun setPromotionsRetentionWindow(window: FolderRetentionWindow)

    suspend fun setHideNotificationPreviews(enabled: Boolean)

    suspend fun setWholeAppFlagSecureEnabled(enabled: Boolean)

    suspend fun setHidePassbookBalances(enabled: Boolean)
}

/**
 * In-memory implementation of [OnboardingQuickSetupPreferencesStore] for tests and previews.
 */
class InMemoryOnboardingQuickSetupPreferencesStore(
    initialPreferences: OnboardingQuickSetupPreferences = OnboardingQuickSetupPreferences(),
) : OnboardingQuickSetupPreferencesStore {
    private val _preferences = MutableStateFlow(initialPreferences)
    override val preferences: StateFlow<OnboardingQuickSetupPreferences> = _preferences.asStateFlow()

    val currentPreferences: OnboardingQuickSetupPreferences
        get() = _preferences.value

    override suspend fun setThemePreference(preference: ThemePreference) {
        _preferences.update { it.copy(themePreference = preference) }
    }

    override suspend fun setDefaultInboxTab(tab: InboxFilterTab) {
        _preferences.update { it.copy(defaultInboxTab = tab) }
    }

    override suspend fun setOtpRetentionWindow(window: OtpRetentionWindow) {
        _preferences.update { it.copy(otpRetentionWindow = window) }
    }

    override suspend fun setPromotionsRetentionWindow(window: FolderRetentionWindow) {
        _preferences.update { it.copy(promotionsRetentionWindow = window) }
    }

    override suspend fun setHideNotificationPreviews(enabled: Boolean) {
        _preferences.update { it.copy(hideNotificationPreviews = enabled) }
    }

    override suspend fun setWholeAppFlagSecureEnabled(enabled: Boolean) {
        _preferences.update { it.copy(wholeAppFlagSecureEnabled = enabled) }
    }

    override suspend fun setHidePassbookBalances(enabled: Boolean) {
        _preferences.update { it.copy(hidePassbookBalances = enabled) }
    }
}
