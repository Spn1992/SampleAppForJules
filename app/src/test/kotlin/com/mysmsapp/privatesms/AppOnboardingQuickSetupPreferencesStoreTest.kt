package com.mysmsapp.privatesms

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DefaultInboxTabPreferencesStore
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.RetentionPreferencesStore
import com.mysmsapp.privatesms.core.designsystem.theme.InMemoryThemePreferenceStore
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.FolderRetentionWindow
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow
import com.mysmsapp.privatesms.feature.finance.PassbookViewModel
import com.mysmsapp.privatesms.feature.settings.SettingsExperiencePreferencesStore
import com.mysmsapp.privatesms.feature.settings.WholeAppFlagSecurePreferencesStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class AppOnboardingQuickSetupPreferencesStoreTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `quick setup facade persists every preference to underlying stores and initializes PassbookViewModel`() =
        runTest {
            val appMetadataDao = database.appMetadataDao()
            val themeStore = InMemoryThemePreferenceStore()
            val defaultTabStore = DefaultInboxTabPreferencesStore(appMetadataDao)
            val retentionStore = RetentionPreferencesStore(appMetadataDao)
            val settingsStore = SettingsExperiencePreferencesStore(appMetadataDao)
            val flagSecureStore = WholeAppFlagSecurePreferencesStore(appMetadataDao)
            val passbookPrivacyStore = PassbookPrivacyPreferencesStore(appMetadataDao)

            val facade =
                AppOnboardingQuickSetupPreferencesStore(
                    themePreferenceStore = themeStore,
                    defaultInboxTabPreferencesStore = defaultTabStore,
                    retentionPreferencesStore = retentionStore,
                    settingsExperiencePreferencesStore = settingsStore,
                    wholeAppFlagSecurePreferencesStore = flagSecureStore,
                    passbookPrivacyPreferencesStore = passbookPrivacyStore,
                )

            val initial = facade.preferences.first()
            assertEquals(ThemePreference.SYSTEM, initial.themePreference)
            assertEquals(InboxFilterTab.ALL_MESSAGES, initial.defaultInboxTab)
            assertEquals(OtpRetentionWindow.OFF, initial.otpRetentionWindow)
            assertEquals(FolderRetentionWindow.OFF, initial.promotionsRetentionWindow)
            assertFalse(initial.hideNotificationPreviews)
            assertFalse(initial.wholeAppFlagSecureEnabled)
            assertFalse(initial.hidePassbookBalances)

            facade.setThemePreference(ThemePreference.AMOLED)
            facade.setDefaultInboxTab(InboxFilterTab.TRANSACTIONS)
            facade.setOtpRetentionWindow(OtpRetentionWindow.DAYS_7)
            facade.setPromotionsRetentionWindow(FolderRetentionWindow.DAYS_30)
            facade.setHideNotificationPreviews(true)
            facade.setWholeAppFlagSecureEnabled(true)
            facade.setHidePassbookBalances(true)

            assertEquals(ThemePreference.AMOLED, themeStore.themeState.value.themePreference)
            assertEquals(InboxFilterTab.TRANSACTIONS, defaultTabStore.observeDefaultTab().first())
            assertEquals(OtpRetentionWindow.DAYS_7, retentionStore.getPreferences().otp)
            assertEquals(FolderRetentionWindow.DAYS_30, retentionStore.getPreferences().promotions)
            assertEquals(FolderRetentionWindow.DAYS_30, facade.preferences.first().promotionsRetentionWindow)
            assertTrue(settingsStore.observePreferences().first().hideNotificationPreviews)
            assertTrue(flagSecureStore.observeWholeAppFlagSecureEnabled().first())
            assertTrue(passbookPrivacyStore.observeHideBalancesDefault().first())

            val passbookVm =
                PassbookViewModel(
                    defaultDispatcher = testDispatcher,
                    ioDispatcher = testDispatcher,
                    passbookPrivacyPreferencesStore = passbookPrivacyStore,
                )
            assertTrue(passbookVm.uiState.value.hideBalances)

            passbookVm.toggleHideBalances()
            assertFalse(passbookVm.uiState.value.hideBalances)
        }
}
