@file:Suppress("LongMethod")

package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeAudienceScope
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreferencesStore
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreset
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeSettings
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeStatusNotifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.TimeZone

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AwayModeSettingsUiAndViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `SettingsHubNavigation exposes AUTO_REPLY under Messaging and Appearance and in search`() {
        assertEquals(
            SettingsSubScreen.MESSAGING_APPEARANCE,
            SettingsSubScreen.AUTO_REPLY.defaultParent(),
        )
        composeRule.setContent {
            val visibility =
                evaluateSettingsSearchVisibility(
                    searchQuery = "auto-reply",
                    uiState =
                        SettingsUiState(
                            installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                        ),
                    hasAppLockCallback = false,
                    hasVaultAndBinCallback = false,
                    hasSpamAndBlockedCallback = false,
                    hasBackupCallback = false,
                )
            assertTrue(visibility.showAutoReply)

            val searchResults =
                buildSettingsSearchResults(
                    visibility = visibility,
                    onOpenAppLockClick = null,
                    onOpenVaultAndRecycleBinClick = null,
                    onOpenSpamAndBlockedClick = null,
                    onOpenBackupClick = null,
                )
            assertTrue(searchResults.any { it.targetSubScreen == SettingsSubScreen.AUTO_REPLY })
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `first enable confirms carrier cost and persists presets, exclusions, cooldown, roaming, and dual SIM`() =
        runTest(testDispatcher) {
            val metadataDao = InMemoryAppMetadataDao()
            val awayStore = AwayModePreferencesStore(appMetadataDao = metadataDao, isUserUnlocked = { true })
            val statusNotifier = RecordingStatusNotifier()
            val dualSimProvider =
                object : ActiveSimProvider {
                    override fun hasReadPhoneStatePermission(): Boolean = true

                    override fun getDefaultSmsSubscriptionId(): Int = 10

                    override fun getActiveSims(): List<ActiveSimSlot> =
                        listOf(
                            ActiveSimSlot(
                                subscriptionId = 10,
                                simSlotIndex = 0,
                                displayName = "Personal",
                                carrierName = "Carrier A",
                                phoneNumber = "+14155550101",
                                isDefaultSms = true,
                            ),
                            ActiveSimSlot(
                                subscriptionId = 20,
                                simSlotIndex = 1,
                                displayName = "Work",
                                carrierName = "Carrier B",
                                phoneNumber = "+14155550102",
                                isDefaultSms = false,
                            ),
                        )
                }

            val viewModel =
                createSettingsViewModel(
                    awayModePreferencesStore = awayStore,
                    awayModeStatusNotifier = statusNotifier,
                    activeSimProvider = dualSimProvider,
                )
            advanceUntilIdle()

            composeRule.setContent {
                val uiState by viewModel.uiState.collectAsState()
                MySmsTheme {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        SettingsAwayModeCard(
                            settings = uiState.awayModeSettings,
                            activeSims = uiState.activeSims,
                            onToggleEnabled = viewModel::onToggleAwayModeEnabled,
                            onConfirmCarrierCostAndEnable = viewModel::onConfirmAwayModeCarrierCostAndEnable,
                            onSelectPreset = viewModel::onSelectAwayModePreset,
                            onSavePresetMessage = viewModel::onSaveAwayModePresetMessage,
                            onSetExpiryDurationMinutes = viewModel::onSetAwayModeExpiryDurationMinutes,
                            onSelectAudienceScope = viewModel::onSelectAwayModeAudienceScope,
                            onAddDoNotReplyExclusion = viewModel::onAddAwayModeDoNotReplyExclusion,
                            onRemoveDoNotReplyExclusion = viewModel::onRemoveAwayModeDoNotReplyExclusion,
                            onSelectCooldownMinutes = viewModel::onSelectAwayModeCooldownMinutes,
                            onTogglePauseWhileRoaming = viewModel::onToggleAwayModePauseWhileRoaming,
                            onToggleSimEnabled = viewModel::onToggleAwayModeSimEnabled,
                        )
                    }
                }
            }

            composeRule.waitForIdle()
            composeRule.onNodeWithTag(AwayModeTestTags.CARD).assertIsDisplayed()
            composeRule.onNodeWithTag(AwayModeTestTags.ENABLE_SWITCH).assertIsOff()

            // Toggling ON before cost confirmation opens the carrier SMS cost confirmation dialog
            composeRule.onNodeWithTag(AwayModeTestTags.ENABLE_SWITCH).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(AwayModeTestTags.COST_DIALOG).assertIsDisplayed()
            assertFalse(viewModel.uiState.value.awayModeSettings.isEnabled)

            // Confirming enables Away Mode, records cost acknowledgment, and notifies status bar
            composeRule.onNodeWithTag(AwayModeTestTags.COST_DIALOG_CONFIRM).performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()
            assertTrue(viewModel.uiState.value.awayModeSettings.isEnabled)
            assertTrue(viewModel.uiState.value.awayModeSettings.carrierCostAcknowledged)
            assertEquals(true, statusNotifier.lastShown?.isEnabled)
            composeRule.onNodeWithTag(AwayModeTestTags.ENABLE_SWITCH).assertIsOn()

            // Switch to Vacation preset and save custom message
            composeRule
                .onNodeWithTag(AwayModeTestTags.presetOption(AwayModePreset.VACATION))
                .performScrollTo()
                .performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()
            composeRule
                .onNodeWithTag(AwayModeTestTags.presetOption(AwayModePreset.VACATION))
                .assertIsSelected()

            composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT).performScrollTo().performTextClearance()
            composeRule
                .onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT)
                .performTextInput("Offline in the mountains until Monday.")
            composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_SAVE_BUTTON).performScrollTo().performClick()
            advanceUntilIdle()
            assertEquals(
                "Offline in the mountains until Monday.",
                viewModel.uiState.value.awayModeSettings
                    .messageForPreset(AwayModePreset.VACATION),
            )

            // Select 1-hour auto-expiry then clear it
            composeRule.onNodeWithTag(AwayModeTestTags.expiryDurationOption(60)).performScrollTo().performClick()
            advanceUntilIdle()
            assertNotNull(viewModel.uiState.value.awayModeSettings.expiresAtEpochMillis)

            composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CLEAR_BUTTON).performScrollTo().performClick()
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.awayModeSettings.expiresAtEpochMillis)

            // Switch audience scope to All personal numbers
            composeRule
                .onNodeWithTag(AwayModeTestTags.audienceOption(AwayModeAudienceScope.ALL_PERSONAL_NUMBERS))
                .performScrollTo()
                .performClick()
            advanceUntilIdle()
            assertEquals(
                AwayModeAudienceScope.ALL_PERSONAL_NUMBERS,
                viewModel.uiState.value.awayModeSettings.audienceScope,
            )

            // Add and remove Do Not Reply number
            composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_INPUT).performScrollTo().performTextInput("+14155550199")
            composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_ADD_BUTTON).performScrollTo().performClick()
            advanceUntilIdle()
            assertTrue(
                viewModel.uiState.value.awayModeSettings.doNotReplyExclusions
                    .contains("+14155550199"),
            )

            composeRule
                .onNodeWithTag(AwayModeTestTags.exclusionRemoveButton("+14155550199"))
                .performScrollTo()
                .performClick()
            advanceUntilIdle()
            assertFalse(
                viewModel.uiState.value.awayModeSettings.doNotReplyExclusions
                    .contains("+14155550199"),
            )

            // Select 24-hour cooldown
            composeRule.onNodeWithTag(AwayModeTestTags.cooldownOption(1440)).performScrollTo().performClick()
            advanceUntilIdle()
            assertEquals(1440, viewModel.uiState.value.awayModeSettings.cooldownMinutes)

            // Toggle Pause while roaming off
            composeRule.onNodeWithTag(AwayModeTestTags.ROAMING_SWITCH).performScrollTo().performClick()
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.awayModeSettings.pauseWhileRoaming)

            // Disable Work SIM (subscriptionId = 20)
            composeRule.onNodeWithTag(AwayModeTestTags.simToggle(20)).performScrollTo().performClick()
            advanceUntilIdle()
            assertFalse(
                viewModel.uiState.value.awayModeSettings
                    .isSimEnabled(20),
            )
            assertTrue(
                viewModel.uiState.value.awayModeSettings
                    .isSimEnabled(10),
            )

            // Safety summary is displayed
            composeRule.onNodeWithTag(AwayModeTestTags.SAFETY_SUMMARY).performScrollTo().assertIsDisplayed()

            // Turning Away Mode off cancels status notification
            composeRule.onNodeWithTag(AwayModeTestTags.ENABLE_SWITCH).performScrollTo().performClick()
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.awayModeSettings.isEnabled)
            assertTrue(statusNotifier.cancelCount >= 1)
        }

    @Test
    @Config(qualifiers = "en-rUS")
    fun `SettingsAwayModeCard formats expiry timestamp with localized short date time in US locale`() {
        assertAwayModeExpiryFormattedForLocale(Locale.US)
    }

    @Test
    @Config(qualifiers = "de-rDE")
    fun `SettingsAwayModeCard formats expiry timestamp with localized short date time in German locale`() {
        assertAwayModeExpiryFormattedForLocale(Locale.GERMANY)
    }

    private fun assertAwayModeExpiryFormattedForLocale(locale: Locale) {
        val originalTimeZone = TimeZone.getDefault()
        val utc = ZoneId.of("UTC")
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val expiresAtMs = ZonedDateTime.of(2026, 5, 15, 14, 30, 0, 0, utc).toInstant().toEpochMilli()
            val settings =
                AwayModeSettings(
                    isEnabled = true,
                    carrierCostAcknowledged = true,
                    expiresAtEpochMillis = expiresAtMs,
                )
            val context = ApplicationProvider.getApplicationContext<Context>()

            composeRule.setContent {
                MySmsTheme {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        SettingsAwayModeCard(
                            settings = settings,
                            activeSims = emptyList(),
                            onToggleEnabled = {},
                            onConfirmCarrierCostAndEnable = {},
                            onSelectPreset = {},
                            onSavePresetMessage = { _, _ -> },
                            onSetExpiryDurationMinutes = {},
                            onSelectAudienceScope = {},
                            onAddDoNotReplyExclusion = {},
                            onRemoveDoNotReplyExclusion = {},
                            onSelectCooldownMinutes = {},
                            onTogglePauseWhileRoaming = {},
                            onToggleSimEnabled = { _, _ -> },
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            val expectedFormatted =
                Instant
                    .ofEpochMilli(expiresAtMs)
                    .atZone(utc)
                    .format(
                        DateTimeFormatter
                            .ofLocalizedDateTime(FormatStyle.SHORT, FormatStyle.SHORT)
                            .withLocale(locale),
                    )
            val expectedText = context.getString(R.string.settings_auto_reply_expiry_active_format, expectedFormatted)
            composeRule.onNodeWithText(expectedText).performScrollTo().assertIsDisplayed()
        } finally {
            TimeZone.setDefault(originalTimeZone)
        }
    }

    private fun createSettingsViewModel(
        awayModePreferencesStore: AwayModePreferencesStore,
        awayModeStatusNotifier: AwayModeStatusNotifier,
        activeSimProvider: ActiveSimProvider,
    ): SettingsViewModel {
        val fakeSmsRoleController =
            object : SmsRoleController {
                override val packageName: String = "com.mysmsapp.privatesms.offline"
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent("test.ROLE_SMS")

                override fun createAppInfoSettingsIntent(): Intent = Intent("test.APP_INFO")
            }
        val fakeOnboardingStore =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit
            }
        val fakeTelephonyGuard =
            TelephonyAccessGuard(
                onboardingStateStore = fakeOnboardingStore,
                smsRoleController = fakeSmsRoleController,
            )
        val fakeInboxCounter =
            object : TelephonyInboxCounter {
                override suspend fun countInboxMessagesReadOnly(): Int = 0
            }
        val fakeInstallSourceDetector =
            object : InstallSourceDetector {
                override fun classifyInstallSource(): InstallSourceClassification =
                    InstallSourceClassification.fromApi33InstallSource(34, 2)

                override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
            }
        return SettingsViewModel(
            context = ApplicationProvider.getApplicationContext(),
            installSourceDetector = fakeInstallSourceDetector,
            smsRoleController = fakeSmsRoleController,
            backgroundInboxSorter =
                DefaultBackgroundInboxSorter(
                    onboardingStateStore = fakeOnboardingStore,
                    smsRoleController = fakeSmsRoleController,
                    accessGuard = fakeTelephonyGuard,
                    inboxCounter = fakeInboxCounter,
                    ioDispatcher = testDispatcher,
                ),
            activeSimProvider = activeSimProvider,
            awayModePreferencesStore = awayModePreferencesStore,
            awayModeStatusNotifier = awayModeStatusNotifier,
            ioDispatcher = testDispatcher,
        )
    }

    private class RecordingStatusNotifier : AwayModeStatusNotifier {
        var lastShown: AwayModeSettings? = null
        var cancelCount: Int = 0

        override fun showOrUpdate(
            settings: AwayModeSettings,
            nowEpochMillis: Long,
        ) {
            if (!settings.isEnabled) {
                cancel()
            } else {
                lastShown = settings
            }
        }

        override fun cancel() {
            cancelCount += 1
        }
    }

    private class InMemoryAppMetadataDao : AppMetadataDao {
        private val state = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

        override suspend fun upsert(entry: AppMetadataEntity) {
            state.value = state.value + (entry.metadataKey to entry)
        }

        override suspend fun getByKey(key: String): AppMetadataEntity? = state.value[key]

        override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> = keys.mapNotNull { state.value[it] }

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = state.map { it[key] }

        override fun observeByKeys(keys: List<String>): Flow<List<AppMetadataEntity>> = state.map { map -> keys.mapNotNull { map[it] } }

        override suspend fun deleteByKey(key: String) {
            state.value = state.value - key
        }
    }
}
