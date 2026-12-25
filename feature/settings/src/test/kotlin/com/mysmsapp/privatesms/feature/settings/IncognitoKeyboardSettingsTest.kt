package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class IncognitoKeyboardSettingsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `WholeAppFlagSecurePreferencesStore defaults incognito keyboard to false and persists updates`() =
        runTest {
            val dao = FakeIncognitoMetadataDao()
            val store = WholeAppFlagSecurePreferencesStore(dao)

            assertFalse(store.isIncognitoKeyboardEnabled())
            assertNull(store.getExplicitIncognitoKeyboardEnabled())
            assertFalse(store.observeIncognitoKeyboardEnabled().first())

            store.setIncognitoKeyboardEnabled(true, nowMillis = 1000L)
            assertTrue(store.isIncognitoKeyboardEnabled())
            assertEquals(true, store.getExplicitIncognitoKeyboardEnabled())
            assertTrue(store.observeIncognitoKeyboardEnabled().first())

            store.setIncognitoKeyboardEnabled(false, nowMillis = 2000L)
            assertFalse(store.isIncognitoKeyboardEnabled())
            assertEquals(false, store.getExplicitIncognitoKeyboardEnabled())
            assertFalse(store.observeIncognitoKeyboardEnabled().first())

            // Simulate erasure clearing metadata table.
            dao.deleteByKey(WholeAppFlagSecurePreferencesStore.KEY_INCOGNITO_KEYBOARD_ENABLED)
            assertFalse(store.isIncognitoKeyboardEnabled())
            assertNull(store.getExplicitIncognitoKeyboardEnabled())
            assertFalse(store.observeIncognitoKeyboardEnabled().first())
        }

    @Test
    fun `SettingsViewModel toggles and persists incognitoKeyboardEnabled with advisory snackbar`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val dao = FakeIncognitoMetadataDao()
                val store = WholeAppFlagSecurePreferencesStore(dao)
                val context = ApplicationProvider.getApplicationContext<Context>()
                val roleController = FakeIncognitoRoleController()
                val onboardingStore = FakeIncognitoOnboardingStore()
                val guard = TelephonyAccessGuard(onboardingStore, roleController)
                val sorter =
                    DefaultBackgroundInboxSorter(
                        onboardingStateStore = onboardingStore,
                        smsRoleController = roleController,
                        accessGuard = guard,
                        inboxCounter =
                            object : TelephonyInboxCounter {
                                override suspend fun countInboxMessagesReadOnly(): Int = 0
                            },
                        ioDispatcher = testDispatcher,
                    )
                val detector =
                    object : InstallSourceDetector {
                        override fun classifyInstallSource(): InstallSourceClassification =
                            InstallSourceClassification.fromApi33InstallSource(34, 2)

                        override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
                    }

                val viewModel =
                    SettingsViewModel(
                        context = context,
                        installSourceDetector = detector,
                        smsRoleController = roleController,
                        backgroundInboxSorter = sorter,
                        distributionFlavor = DistributionFlavor.OFFLINE,
                        wholeAppFlagSecurePreferencesStore = store,
                    )
                advanceUntilIdle()

                assertFalse(viewModel.uiState.value.incognitoKeyboardEnabled)

                viewModel.onToggleIncognitoKeyboard(true)
                advanceUntilIdle()
                assertTrue(viewModel.uiState.value.incognitoKeyboardEnabled)
                assertTrue(store.isIncognitoKeyboardEnabled())
                assertEquals(
                    context.getString(R.string.settings_status_incognito_keyboard_enabled),
                    viewModel.uiState.value.snackbarEvent
                        ?.message,
                )

                viewModel.onToggleIncognitoKeyboard(false)
                advanceUntilIdle()
                assertFalse(viewModel.uiState.value.incognitoKeyboardEnabled)
                assertFalse(store.isIncognitoKeyboardEnabled())
                assertEquals(
                    context.getString(R.string.settings_status_incognito_keyboard_disabled),
                    viewModel.uiState.value.snackbarEvent
                        ?.message,
                )
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun `notificationsPrivacySubScreenItems renders incognito keyboard card with switch semantics and toggle`() {
        val toggledValues = mutableListOf<Boolean>()
        val uiState =
            SettingsUiState(
                incognitoKeyboardEnabled = false,
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
            )

        composeRule.setContent {
            MySmsTheme {
                val summaries = SettingsHubSummaries(uiState = uiState)
                LazyColumn(
                    modifier =
                        androidx.compose.ui.Modifier
                            .testTag("privacy_list"),
                ) {
                    notificationsPrivacySubScreenItems(
                        uiState = uiState,
                        summaries = summaries,
                        onOpenAppNotificationSettings = {},
                        onOpenChannelSettings = {},
                        onToggleHideNotificationPreviews = {},
                        onOpenRepeatUnreadAlerts = {},
                        onOpenNotificationActionButtons = {},
                        onOpenQuietHours = {},
                        onOpenPerSimNotificationChannels = {},
                        onSelectOemSkin = {},
                        onOpenBatteryOptimizationSettingsClick = {},
                        onRequestContactsPermissionClick = {},
                        onOpenContactsAppInfoClick = {},
                        onDismissRootWarning = {},
                        onToggleWholeAppFlagSecure = {},
                        onToggleIncognitoKeyboard = { toggledValues += it },
                        onSelectOtpClipboardAutoClearSeconds = {},
                        onOpenAppLockClick = null,
                        onOpenVaultAndRecycleBinClick = null,
                        onOpenSpamAndBlockedClick = null,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("privacy_list").performScrollToKey(SettingsItemKeys.NP_INCOGNITO_KEYBOARD)
        composeRule.waitForIdle()

        val isSwitch = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
        composeRule.onNodeWithTag(SettingsWaveU2TestTags.INCOGNITO_KEYBOARD_CARD).assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsWaveU2TestTags.INCOGNITO_KEYBOARD_SWITCH)
            .assertIsDisplayed()
            .assert(isSwitch)
            .assertIsOff()
        composeRule
            .onNodeWithText("Enforcement depends on the active keyboard.", substring = true)
            .assertIsDisplayed()

        composeRule.onNodeWithTag(SettingsWaveU2TestTags.INCOGNITO_KEYBOARD_SWITCH).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(true), toggledValues)
    }

    @Test
    fun `SettingsIncognitoKeyboardCard reflects enabled state and invokes callback when toggled off`() {
        val toggledValues = mutableListOf<Boolean>()

        composeRule.setContent {
            MySmsTheme {
                SettingsIncognitoKeyboardCard(
                    enabled = true,
                    onToggle = { toggledValues += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(SettingsWaveU2TestTags.INCOGNITO_KEYBOARD_SWITCH)
            .assertIsOn()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(false), toggledValues)
    }

    private class FakeIncognitoMetadataDao : AppMetadataDao {
        private val entries = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

        override suspend fun getByKey(key: String): AppMetadataEntity? = entries.value[key]

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = entries.map { it[key] }

        override suspend fun upsert(entity: AppMetadataEntity) {
            entries.value = entries.value + (entity.metadataKey to entity)
        }

        override suspend fun deleteByKey(key: String) {
            entries.value = entries.value - key
        }
    }

    private class FakeIncognitoRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("TEST_ROLE")

        override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }

    private class FakeIncognitoOnboardingStore : OnboardingStateStore {
        private val flow = MutableStateFlow(OnboardingCompletionState.Completed)

        override val completionState: StateFlow<OnboardingCompletionState> = flow

        override fun completionStateSync(): OnboardingCompletionState = OnboardingCompletionState.Completed

        override suspend fun markOnboardingCompleted() = Unit

        override suspend fun resetOnboarding() = Unit
    }
}
