package com.mysmsapp.privatesms.feature.settings

import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import com.mysmsapp.privatesms.core.telephony.mms.carrier.LongSmsToMmsConversionMode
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveV8LongSmsToMmsSettingsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `SettingsExperiencePreferencesStore persists long SMS-to-MMS mode and clamped threshold`() =
        runTest(testDispatcher) {
            val metadataDao = InMemoryMetadataDao()
            val store = SettingsExperiencePreferencesStore(metadataDao)

            val defaults = store.observePreferences().first()
            assertEquals(LongSmsToMmsModeOption.CARRIER_DEFAULT, defaults.longSmsToMmsMode)
            assertEquals(
                SettingsExperiencePreferencesStore.DEFAULT_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD,
                defaults.longSmsToMmsCustomThreshold,
            )
            assertEquals(LongSmsToMmsConversionMode.CarrierDefault, defaults.toLongSmsToMmsConversionMode())

            store.setLongSmsToMmsMode(LongSmsToMmsModeOption.ALWAYS_SMS, nowMillis = 100L)
            val alwaysSms = store.observePreferences().first()
            assertEquals(LongSmsToMmsModeOption.ALWAYS_SMS, alwaysSms.longSmsToMmsMode)
            assertEquals(LongSmsToMmsConversionMode.AlwaysSms, alwaysSms.toLongSmsToMmsConversionMode())

            store.setLongSmsToMmsMode(LongSmsToMmsModeOption.CUSTOM_THRESHOLD, nowMillis = 200L)
            store.setLongSmsToMmsCustomThreshold(threshold = 5, nowMillis = 201L)
            val custom5 = store.observePreferences().first()
            assertEquals(LongSmsToMmsModeOption.CUSTOM_THRESHOLD, custom5.longSmsToMmsMode)
            assertEquals(5, custom5.longSmsToMmsCustomThreshold)
            assertEquals(
                LongSmsToMmsConversionMode.CustomSegmentThreshold(5),
                custom5.toLongSmsToMmsConversionMode(),
            )

            // Out-of-bounds values clamp safely to MIN..MAX
            store.setLongSmsToMmsCustomThreshold(threshold = 0, nowMillis = 300L)
            assertEquals(
                SettingsExperiencePreferencesStore.MIN_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD,
                store.observePreferences().first().longSmsToMmsCustomThreshold,
            )
            store.setLongSmsToMmsCustomThreshold(threshold = 99, nowMillis = 400L)
            assertEquals(
                SettingsExperiencePreferencesStore.MAX_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD,
                store.observePreferences().first().longSmsToMmsCustomThreshold,
            )
        }

    @Test
    fun `SettingsViewModel updates long SMS-to-MMS mode and custom threshold with persistence and feedback`() =
        runTest(testDispatcher) {
            val metadataDao = InMemoryMetadataDao()
            val store = SettingsExperiencePreferencesStore(metadataDao)
            val viewModel = createSettingsViewModel(store)
            advanceUntilIdle()

            assertEquals(LongSmsToMmsModeOption.CARRIER_DEFAULT, viewModel.uiState.value.longSmsToMmsMode)

            viewModel.onSelectLongSmsToMmsMode(LongSmsToMmsModeOption.ALWAYS_SMS)
            advanceUntilIdle()
            assertEquals(LongSmsToMmsModeOption.ALWAYS_SMS, viewModel.uiState.value.longSmsToMmsMode)
            assertTrue(
                viewModel.uiState.value.snackbarEvent
                    ?.message
                    .orEmpty()
                    .contains("always send as SMS", ignoreCase = true),
            )
            assertEquals(
                LongSmsToMmsModeOption.ALWAYS_SMS,
                store.observePreferences().first().longSmsToMmsMode,
            )

            viewModel.onSelectLongSmsToMmsCustomThreshold(7)
            advanceUntilIdle()
            assertEquals(LongSmsToMmsModeOption.CUSTOM_THRESHOLD, viewModel.uiState.value.longSmsToMmsMode)
            assertEquals(7, viewModel.uiState.value.longSmsToMmsCustomThreshold)
            assertTrue(
                viewModel.uiState.value.snackbarEvent
                    ?.message
                    .orEmpty()
                    .contains("7 messages", ignoreCase = true),
            )
            val persisted = store.observePreferences().first()
            assertEquals(LongSmsToMmsModeOption.CUSTOM_THRESHOLD, persisted.longSmsToMmsMode)
            assertEquals(7, persisted.longSmsToMmsCustomThreshold)

            viewModel.onSelectLongSmsToMmsMode(LongSmsToMmsModeOption.CARRIER_DEFAULT)
            advanceUntilIdle()
            assertEquals(LongSmsToMmsModeOption.CARRIER_DEFAULT, viewModel.uiState.value.longSmsToMmsMode)
            assertEquals(
                LongSmsToMmsModeOption.CARRIER_DEFAULT,
                store.observePreferences().first().longSmsToMmsMode,
            )
        }

    @Test
    fun `SettingsLongSmsToMmsCard renders accessible 48dp options and toggles custom limit selector`() {
        var selectedMode by mutableStateOf(LongSmsToMmsModeOption.CARRIER_DEFAULT)
        var customThreshold by mutableIntStateOf(4)

        composeRule.setContent {
            MySmsTheme {
                SettingsLongSmsToMmsCard(
                    selectedMode = selectedMode,
                    customThreshold = customThreshold,
                    onSelectMode = { selectedMode = it },
                    onSelectCustomThreshold = { customThreshold = it },
                )
            }
        }

        val carrierTag = SettingsWaveV8TestTags.longSmsToMmsModeOption(LongSmsToMmsModeOption.CARRIER_DEFAULT)
        val customTag = SettingsWaveV8TestTags.longSmsToMmsModeOption(LongSmsToMmsModeOption.CUSTOM_THRESHOLD)
        val alwaysTag = SettingsWaveV8TestTags.longSmsToMmsModeOption(LongSmsToMmsModeOption.ALWAYS_SMS)

        composeRule.onNodeWithTag(SettingsWaveV8TestTags.LONG_SMS_TO_MMS_CARD).assertIsDisplayed()
        composeRule
            .onNodeWithTag(carrierTag)
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(customTag)
            .assertIsNotSelected()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(alwaysTag)
            .assertIsNotSelected()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(SettingsWaveV8TestTags.LONG_SMS_TO_MMS_THRESHOLD_GROUP).assertDoesNotExist()

        composeRule.onNodeWithTag(customTag).performClick()
        composeRule.waitForIdle()

        assertEquals(LongSmsToMmsModeOption.CUSTOM_THRESHOLD, selectedMode)
        composeRule.onNodeWithTag(SettingsWaveV8TestTags.LONG_SMS_TO_MMS_THRESHOLD_GROUP).assertIsDisplayed()
        val threshold5Tag = SettingsWaveV8TestTags.longSmsToMmsThresholdOption(5)
        composeRule
            .onNodeWithTag(threshold5Tag)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(5, customThreshold)
        composeRule.onNodeWithTag(threshold5Tag).assertIsSelected()

        composeRule.onNodeWithTag(alwaysTag).performClick()
        composeRule.waitForIdle()

        assertEquals(LongSmsToMmsModeOption.ALWAYS_SMS, selectedMode)
        composeRule.onNodeWithTag(SettingsWaveV8TestTags.LONG_SMS_TO_MMS_THRESHOLD_GROUP).assertDoesNotExist()
    }

    @Test
    fun `SettingsScreen renders SettingsLongSmsToMmsCard inside Messaging and Appearance sub-screen`() {
        var selectedMode by mutableStateOf(LongSmsToMmsModeOption.CARRIER_DEFAULT)
        var customThreshold by mutableIntStateOf(4)

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState =
                        SettingsUiState(
                            isSmsRoleHeld = true,
                            installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                            longSmsToMmsMode = selectedMode,
                            longSmsToMmsCustomThreshold = customThreshold,
                        ),
                    onBackClick = null,
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onSelectLongSmsToMmsMode = { selectedMode = it },
                    onSelectLongSmsToMmsCustomThreshold = { customThreshold = it },
                )
            }
        }

        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_MESSAGING)
        composeRule
            .scrollToSettingsTag(SettingsWaveV8TestTags.LONG_SMS_TO_MMS_CARD)
            .assertIsDisplayed()

        composeRule
            .onNodeWithTag(SettingsWaveV8TestTags.longSmsToMmsModeOption(LongSmsToMmsModeOption.ALWAYS_SMS))
            .performClick()
        composeRule.waitForIdle()
        assertEquals(LongSmsToMmsModeOption.ALWAYS_SMS, selectedMode)
    }

    private fun createSettingsViewModel(store: SettingsExperiencePreferencesStore): SettingsViewModel {
        val roleController = FakeRoleController()
        val onboardingStore = FakeOnboardingStore()
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = onboardingStore,
                smsRoleController = roleController,
                accessGuard = TelephonyAccessGuard(onboardingStore, roleController),
                inboxCounter =
                    object : TelephonyInboxCounter {
                        override suspend fun countInboxMessagesReadOnly(): Int = 0
                    },
                ioDispatcher = testDispatcher,
            )
        return SettingsViewModel(
            context = ApplicationProvider.getApplicationContext(),
            installSourceDetector = FakeInstallSourceDetector(),
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
            settingsExperiencePreferencesStore = store,
        )
    }

    private class InMemoryMetadataDao : AppMetadataDao {
        private val entries = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = entries.map { it[key] }

        override suspend fun getByKey(key: String): AppMetadataEntity? = entries.value[key]

        override suspend fun upsert(entity: AppMetadataEntity) {
            entries.value = entries.value + (entity.metadataKey to entity)
        }

        override suspend fun deleteByKey(key: String) {
            entries.value = entries.value - key
        }
    }

    private class FakeRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("test.ROLE_SMS")

        override fun createAppInfoSettingsIntent(): Intent = Intent("test.APP_INFO")
    }

    private class FakeOnboardingStore : OnboardingStateStore {
        private val state = MutableStateFlow(OnboardingCompletionState.Completed)
        override val completionState: StateFlow<OnboardingCompletionState> = state

        override fun completionStateSync(): OnboardingCompletionState = state.value

        override suspend fun markOnboardingCompleted() {
            state.value = OnboardingCompletionState.Completed
        }

        override suspend fun resetOnboarding() = Unit
    }

    private class FakeInstallSourceDetector : InstallSourceDetector {
        override fun classifyInstallSource(): InstallSourceClassification = InstallSourceClassification.fromApi33InstallSource(34, 2)

        override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
    }
}
