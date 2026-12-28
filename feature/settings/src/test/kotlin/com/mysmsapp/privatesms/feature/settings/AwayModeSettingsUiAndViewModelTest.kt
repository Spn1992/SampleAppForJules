@file:Suppress("LongMethod")

package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeAudienceScope
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeExpirationScheduler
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
    fun `SettingsHubNavigation exposes AUTO_REPLY under Messaging and SIM and in search`() {
        assertEquals(
            SettingsSubScreen.MESSAGING_SIM,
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
            assertTrue(visibility.isMatched(SettingsItemKeys.MSG_DRILLDOWN_AUTO_REPLY))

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
            composeRule.onNodeWithTag(AwayModeTestTags.CONFIG_DISCLOSURE_TOGGLE).assertIsDisplayed()
            composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT).assertDoesNotExist()

            // Toggling ON before cost confirmation opens the carrier SMS cost confirmation dialog
            composeRule.onNodeWithTag(AwayModeTestTags.ENABLE_SWITCH).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(AwayModeTestTags.COST_DIALOG).assertIsDisplayed()
            assertFalse(viewModel.uiState.value.awayModeSettings.isEnabled)

            // Confirming enables Away Mode, records cost acknowledgment, notifies status bar, and auto-expands sections
            composeRule.onNodeWithTag(AwayModeTestTags.COST_DIALOG_CONFIRM).performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()
            assertTrue(viewModel.uiState.value.awayModeSettings.isEnabled)
            assertTrue(viewModel.uiState.value.awayModeSettings.carrierCostAcknowledged)
            assertEquals(true, statusNotifier.lastShown?.isEnabled)
            composeRule.onNodeWithTag(AwayModeTestTags.ENABLE_SWITCH).assertIsOn()
            composeRule.onNodeWithTag(AwayModeTestTags.CONFIG_DISCLOSURE_TOGGLE).assertDoesNotExist()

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

    @Suppress("LongParameterList")
    private fun createSettingsViewModel(
        awayModePreferencesStore: AwayModePreferencesStore,
        awayModeStatusNotifier: AwayModeStatusNotifier,
        activeSimProvider: ActiveSimProvider,
        contactsResolver: ContactsResolver? = null,
        awayModeExpirationScheduler: AwayModeExpirationScheduler? = null,
        awayModeClockMillis: () -> Long = System::currentTimeMillis,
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
            awayModeExpirationScheduler = awayModeExpirationScheduler,
            awayModeClockMillis = awayModeClockMillis,
            contactsResolver = contactsResolver,
            ioDispatcher = testDispatcher,
        )
    }

    private class RecordingExpirationScheduler : AwayModeExpirationScheduler {
        val scheduledExpiries = mutableListOf<Long>()
        var cancelCount: Int = 0

        override fun scheduleExpiration(
            expiresAtEpochMillis: Long,
            nowEpochMillis: Long,
        ) {
            scheduledExpiries += expiresAtEpochMillis
        }

        override fun cancelExpiration() {
            cancelCount++
        }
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

    private class FakeContactsResolver(
        var granted: Boolean = true,
        private val uriResults: MutableMap<Uri, List<ContactSummary>> = mutableMapOf(),
    ) : ContactsResolver {
        override fun hasReadContactsPermission(): Boolean = granted

        override fun lookupByPhoneNumber(address: String): ContactSummary? = null

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> =
            if (granted) uriResults[contactUri].orEmpty() else emptyList()
    }

    @Test
    fun `away mode contact picker resolves single, multi-number, empty, null, unavailable, and permission fallback`() =
        runTest(testDispatcher) {
            val singleUri = Uri.parse("content://contacts/away-1")
            val multiUri = Uri.parse("content://contacts/away-2")
            val emptyUri = Uri.parse("content://contacts/away-3")
            val resolver =
                FakeContactsResolver(
                    granted = true,
                    uriResults =
                        mutableMapOf(
                            singleUri to
                                listOf(
                                    ContactSummary(
                                        displayName = "Ananya",
                                        phoneNumber = "+919876500001",
                                        phoneTypeLabel = "Mobile",
                                    ),
                                ),
                            multiUri to
                                listOf(
                                    ContactSummary(
                                        displayName = "Rohan",
                                        phoneNumber = "+919876500002",
                                        phoneTypeLabel = "Mobile",
                                    ),
                                    ContactSummary(
                                        displayName = "Rohan",
                                        phoneNumber = "+919876500003",
                                        phoneTypeLabel = "Work",
                                    ),
                                ),
                            emptyUri to emptyList(),
                        ),
                )
            val awayStore =
                AwayModePreferencesStore(
                    appMetadataDao = InMemoryAppMetadataDao(),
                    isUserUnlocked = { true },
                )
            val emptySimProvider =
                object : ActiveSimProvider {
                    override fun hasReadPhoneStatePermission(): Boolean = false

                    override fun getDefaultSmsSubscriptionId(): Int = -1

                    override fun getActiveSims(): List<ActiveSimSlot> = emptyList()
                }
            val viewModel =
                createSettingsViewModel(
                    awayModePreferencesStore = awayStore,
                    awayModeStatusNotifier = RecordingStatusNotifier(),
                    activeSimProvider = emptySimProvider,
                    contactsResolver = resolver,
                )
            advanceUntilIdle()

            // Single-number contact adds exclusion directly without populating picked exclusion event
            viewModel.onPickedAwayModeExclusionContactUri(singleUri)
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.awayModePickedExclusionEvent)
            assertEquals(
                listOf("+919876500001"),
                viewModel.uiState.value.awayModeSettings.doNotReplyExclusions,
            )
            assertEquals(
                listOf("+919876500001"),
                awayStore.loadSettings().doNotReplyExclusions,
            )

            // Picking the same single-number contact again shows duplicate notice without duplicating entry
            val context = ApplicationProvider.getApplicationContext<Context>()
            viewModel.onPickedAwayModeExclusionContactUri(singleUri)
            advanceUntilIdle()
            assertEquals(
                listOf("+919876500001"),
                viewModel.uiState.value.awayModeSettings.doNotReplyExclusions,
            )
            assertEquals(
                context.getString(R.string.settings_status_auto_reply_exclusion_duplicate),
                viewModel.uiState.value.snackbarEvent
                    ?.message,
            )

            // Null cancellation leaves state untouched
            viewModel.onPickedAwayModeExclusionContactUri(null)
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.awayModePickedExclusionEvent)
            assertTrue(
                viewModel.uiState.value.awayModeMultiNumberChoices
                    .isEmpty(),
            )

            // Multi-number contact populates dialog choices and selection adds exclusion directly
            viewModel.onPickedAwayModeExclusionContactUri(multiUri)
            advanceUntilIdle()
            assertEquals(2, viewModel.uiState.value.awayModeMultiNumberChoices.size)
            viewModel.onSelectAwayModeMultiNumberContact(viewModel.uiState.value.awayModeMultiNumberChoices[1])
            advanceUntilIdle()
            assertTrue(
                viewModel.uiState.value.awayModeMultiNumberChoices
                    .isEmpty(),
            )
            assertNull(viewModel.uiState.value.awayModePickedExclusionEvent)
            assertEquals(
                listOf("+919876500001", "+919876500003"),
                viewModel.uiState.value.awayModeSettings.doNotReplyExclusions,
            )

            // Empty-number contact surfaces polite error snackbar
            viewModel.onPickedAwayModeExclusionContactUri(emptyUri)
            advanceUntilIdle()
            assertEquals(
                context.getString(R.string.settings_auto_reply_contact_no_phone_number),
                viewModel.uiState.value.snackbarEvent
                    ?.message,
            )

            // Unavailable contacts app surfaces polite error snackbar
            viewModel.onAwayModeContactPickerUnavailable()
            assertEquals(
                context.getString(R.string.settings_auto_reply_contact_picker_unavailable),
                viewModel.uiState.value.snackbarEvent
                    ?.message,
            )

            // Missing READ_CONTACTS falls back to permission request and auto-resolves on grant
            viewModel.onRemoveAwayModeDoNotReplyExclusion("+919876500001")
            advanceUntilIdle()
            resolver.granted = false
            viewModel.onPickedAwayModeExclusionContactUri(singleUri)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.hasRequestedContactsPermission)
            resolver.granted = true
            viewModel.onContactsPermissionResult(granted = true)
            advanceUntilIdle()
            assertTrue(
                viewModel.uiState.value.awayModeSettings.doNotReplyExclusions
                    .contains("+919876500001"),
            )
            assertNull(viewModel.uiState.value.awayModePickedExclusionEvent)
        }

    @Test
    fun `away mode exclusion contact picker button has 48dp target, adds directly from multi-number dialog without dirty draft`() {
        var awayState by mutableStateOf(
            AwayModeSettings(
                isEnabled = true,
                carrierCostAcknowledged = true,
            ),
        )
        var multiChoices by mutableStateOf<List<ContactSummary>>(emptyList())
        var pickClicks = 0

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState =
                        SettingsUiState(
                            installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                            isSmsRoleHeld = true,
                            isNotificationsGranted = true,
                            awayModeSettings = awayState,
                            awayModeMultiNumberChoices = multiChoices,
                        ),
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onAddAwayModeDoNotReplyExclusion = { number ->
                        awayState = awayState.copy(doNotReplyExclusions = awayState.doNotReplyExclusions + number)
                    },
                    onPickAwayModeExclusionContactClick = { pickClicks += 1 },
                    onSelectAwayModeMultiNumberContact = { contact ->
                        multiChoices = emptyList()
                        awayState =
                            awayState.copy(
                                doNotReplyExclusions = (awayState.doNotReplyExclusions + contact.phoneNumber).distinct(),
                            )
                    },
                    onDismissAwayModeMultiNumberContactDialog = { multiChoices = emptyList() },
                )
            }
        }

        // Open Messaging -> Auto-Reply
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_MESSAGING)
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_AUTO_REPLY).performClick()
        composeRule.waitForIdle()

        // Verify 48dp contact picker trailing button
        composeRule
            .scrollToSettingsTag(AwayModeTestTags.EXCLUSION_PICK_CONTACT_BUTTON)
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, pickClicks)

        // Open MultiNumberContactPickerDialog and select the second option
        multiChoices =
            listOf(
                ContactSummary(displayName = "Meera", phoneNumber = "+919800099991", phoneTypeLabel = "Mobile"),
                ContactSummary(displayName = "Meera", phoneNumber = "+919800099992", phoneTypeLabel = "Work"),
            )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.MULTI_NUMBER_PICKER_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithTag("${AwayModeTestTags.MULTI_NUMBER_PICKER_OPTION_PREFIX}_1")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        // Exclusion is added directly without populating exclusionDraft or prompting discard on Back
        assertEquals(listOf("+919800099992"), awayState.doNotReplyExclusions)
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SUBSCREEN_BACK_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.BACK_DISCARD_DIALOG).assertDoesNotExist()
    }

    @Test
    fun `SettingsViewModel schedules replaces and cancels Away Mode expiration job across duration and toggle changes`() =
        runTest(testDispatcher) {
            val metadataDao = InMemoryAppMetadataDao()
            val awayStore = AwayModePreferencesStore(appMetadataDao = metadataDao, isUserUnlocked = { true })
            val statusNotifier = RecordingStatusNotifier()
            val expirationScheduler = RecordingExpirationScheduler()
            var now = 1_750_000_000_000L
            awayStore.setCarrierCostAcknowledged(true, nowMillis = now)

            val viewModel =
                createSettingsViewModel(
                    awayModePreferencesStore = awayStore,
                    awayModeStatusNotifier = statusNotifier,
                    activeSimProvider = com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider,
                    awayModeExpirationScheduler = expirationScheduler,
                    awayModeClockMillis = { now },
                )
            advanceUntilIdle()

            // Enabling without expiry does not schedule expiration
            viewModel.onToggleAwayModeEnabled(true)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.awayModeSettings.isEnabled)
            assertTrue(expirationScheduler.scheduledExpiries.isEmpty())

            // Setting 30-minute expiry schedules expiration job
            viewModel.onSetAwayModeExpiryDurationMinutes(30)
            advanceUntilIdle()
            val firstExpiry = now + 30 * 60_000L
            assertEquals(firstExpiry, viewModel.uiState.value.awayModeSettings.expiresAtEpochMillis)
            assertEquals(firstExpiry, expirationScheduler.scheduledExpiries.lastOrNull())

            // Changing to 120-minute expiry replaces expiration job with updated timestamp
            now += 5 * 60_000L
            viewModel.onSetAwayModeExpiryDurationMinutes(120)
            advanceUntilIdle()
            val secondExpiry = now + 120 * 60_000L
            assertEquals(secondExpiry, viewModel.uiState.value.awayModeSettings.expiresAtEpochMillis)
            assertEquals(secondExpiry, expirationScheduler.scheduledExpiries.lastOrNull())

            // Switching back to indefinite (null) cancels expiration job
            val cancelsBeforeIndefinite = expirationScheduler.cancelCount
            viewModel.onSetAwayModeExpiryDurationMinutes(null)
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.awayModeSettings.expiresAtEpochMillis)
            assertTrue(expirationScheduler.cancelCount > cancelsBeforeIndefinite)

            // Setting expiry again then disabling Away Mode cancels expiration job
            viewModel.onSetAwayModeExpiryDurationMinutes(60)
            advanceUntilIdle()
            val cancelsBeforeDisable = expirationScheduler.cancelCount
            viewModel.onToggleAwayModeEnabled(false)
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.awayModeSettings.isEnabled)
            assertNull(viewModel.uiState.value.awayModeSettings.expiresAtEpochMillis)
            assertTrue(expirationScheduler.cancelCount > cancelsBeforeDisable)
        }

    @Test
    fun `opening Settings proactively reconciles persisted expired Away Mode state`() =
        runTest(testDispatcher) {
            val metadataDao = InMemoryAppMetadataDao()
            val awayStore = AwayModePreferencesStore(appMetadataDao = metadataDao, isUserUnlocked = { true })
            val statusNotifier = RecordingStatusNotifier()
            val expirationScheduler = RecordingExpirationScheduler()
            val now = 1_750_000_000_000L
            val pastExpiry = now - 15 * 60_000L

            awayStore.setCarrierCostAcknowledged(true, nowMillis = now - 60 * 60_000L)
            awayStore.setEnabled(true, nowMillis = now - 60 * 60_000L)
            awayStore.setExpiresAtEpochMillis(pastExpiry, nowMillis = now - 60 * 60_000L)

            val viewModel =
                createSettingsViewModel(
                    awayModePreferencesStore = awayStore,
                    awayModeStatusNotifier = statusNotifier,
                    activeSimProvider = com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider,
                    awayModeExpirationScheduler = expirationScheduler,
                    awayModeClockMillis = { now },
                )
            advanceUntilIdle()

            assertFalse(viewModel.uiState.value.awayModeSettings.isEnabled)
            assertNull(viewModel.uiState.value.awayModeSettings.expiresAtEpochMillis)
            val persisted = awayStore.loadSettings()
            assertFalse(persisted.isEnabled)
            assertNull(persisted.expiresAtEpochMillis)
            assertTrue(statusNotifier.cancelCount >= 1)
            assertNull(statusNotifier.lastShown)
            assertTrue(expirationScheduler.scheduledExpiries.isEmpty())
            assertTrue(expirationScheduler.cancelCount >= 1)
        }

    @Test
    fun `re-enabling Away Mode clears stale past expiresAtEpochMillis and schedules valid future expiry`() =
        runTest(testDispatcher) {
            val metadataDao = InMemoryAppMetadataDao()
            val awayStore = AwayModePreferencesStore(appMetadataDao = metadataDao, isUserUnlocked = { true })
            val statusNotifier = RecordingStatusNotifier()
            val expirationScheduler = RecordingExpirationScheduler()
            var now = 1_750_000_000_000L
            awayStore.setCarrierCostAcknowledged(true, nowMillis = now)

            val viewModel =
                createSettingsViewModel(
                    awayModePreferencesStore = awayStore,
                    awayModeStatusNotifier = statusNotifier,
                    activeSimProvider = com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider,
                    awayModeExpirationScheduler = expirationScheduler,
                    awayModeClockMillis = { now },
                )
            advanceUntilIdle()

            // Pick a 30-minute duration while disabled, then advance clock past that expiry before enabling
            viewModel.onSetAwayModeExpiryDurationMinutes(30)
            advanceUntilIdle()
            assertEquals(now + 30 * 60_000L, viewModel.uiState.value.awayModeSettings.expiresAtEpochMillis)

            now += 60 * 60_000L
            viewModel.onToggleAwayModeEnabled(true)
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.awayModeSettings.isEnabled)
            assertNull(
                "Stale past expiresAtEpochMillis must not leak into newly enabled Away Mode session",
                viewModel.uiState.value.awayModeSettings.expiresAtEpochMillis,
            )
            assertNull(awayStore.loadSettings().expiresAtEpochMillis)
            assertTrue(expirationScheduler.scheduledExpiries.isEmpty())

            // Now disable, pre-select a future 60-minute expiry, and re-enable before it elapses
            viewModel.onToggleAwayModeEnabled(false)
            advanceUntilIdle()
            viewModel.onSetAwayModeExpiryDurationMinutes(60)
            advanceUntilIdle()
            val expectedFutureExpiry = now + 60 * 60_000L

            viewModel.onToggleAwayModeEnabled(true)
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.awayModeSettings.isEnabled)
            assertEquals(expectedFutureExpiry, viewModel.uiState.value.awayModeSettings.expiresAtEpochMillis)
            assertEquals(expectedFutureExpiry, expirationScheduler.scheduledExpiries.lastOrNull())
        }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AwayModeDiscardAndDisclosureTest {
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

    @Test
    fun `disabled away mode hides secondary sections until disclosure toggle or enable`() {
        var settingsState by mutableStateOf(
            AwayModeSettings(
                isEnabled = false,
                carrierCostAcknowledged = true,
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsAwayModeCard(
                        settings = settingsState,
                        activeSims = emptyList(),
                        onToggleEnabled = { enabled -> settingsState = settingsState.copy(isEnabled = enabled) },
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

        composeRule.onNodeWithTag(AwayModeTestTags.ENABLE_SWITCH).assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.COST_NOTICE).assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.CONFIG_DISCLOSURE_TOGGLE).assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT).assertDoesNotExist()
        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_MANUAL).assertDoesNotExist()
        composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_INPUT).assertDoesNotExist()
        composeRule.onNodeWithTag(AwayModeTestTags.ROAMING_SWITCH).assertDoesNotExist()
        composeRule.onNodeWithTag(AwayModeTestTags.SAFETY_SUMMARY).assertDoesNotExist()

        // Tapping disclosure toggle expands sections while still disabled
        composeRule.onNodeWithTag(AwayModeTestTags.CONFIG_DISCLOSURE_TOGGLE).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.SAFETY_SUMMARY).performScrollTo().assertIsDisplayed()

        // Tapping disclosure toggle again collapses sections
        composeRule.onNodeWithTag(AwayModeTestTags.CONFIG_DISCLOSURE_TOGGLE).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT).assertDoesNotExist()

        // Enabling Away Mode automatically expands all sections
        composeRule.onNodeWithTag(AwayModeTestTags.ENABLE_SWITCH).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.CONFIG_DISCLOSURE_TOGGLE).assertDoesNotExist()
        composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.SAFETY_SUMMARY).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `switching presets with unsaved message prompts discard and preserves exclusion draft`() {
        var settingsState by mutableStateOf(
            AwayModeSettings(
                isEnabled = true,
                carrierCostAcknowledged = true,
                activePreset = AwayModePreset.DRIVING,
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsAwayModeCard(
                        settings = settingsState,
                        activeSims = emptyList(),
                        onToggleEnabled = {},
                        onConfirmCarrierCostAndEnable = {},
                        onSelectPreset = { preset -> settingsState = settingsState.copy(activePreset = preset) },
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

        // Enter unsaved message draft and unsaved exclusion draft
        composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT).performTextInput("Unsaved driving reply")
        composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_INPUT).performScrollTo().performTextInput("+14155550123")
        composeRule.waitForIdle()

        // Tapping Vacation preset opens discard dialog
        composeRule
            .onNodeWithTag(AwayModeTestTags.presetOption(AwayModePreset.VACATION))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.PRESET_DISCARD_DIALOG).assertIsDisplayed()
        assertEquals(AwayModePreset.DRIVING, settingsState.activePreset)

        // Keep editing preserves draft and active preset
        composeRule.onNodeWithTag(AwayModeTestTags.PRESET_DISCARD_KEEP_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.PRESET_DISCARD_DIALOG).assertDoesNotExist()
        assertEquals(AwayModePreset.DRIVING, settingsState.activePreset)
        composeRule
            .onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT)
            .performScrollTo()
            .assertTextContains("Unsaved driving reply")

        // Confirming discard switches preset without clearing exclusion draft
        composeRule
            .onNodeWithTag(AwayModeTestTags.presetOption(AwayModePreset.VACATION))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.PRESET_DISCARD_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(AwayModePreset.VACATION, settingsState.activePreset)
        composeRule
            .onNodeWithTag(AwayModeTestTags.presetOption(AwayModePreset.VACATION))
            .performScrollTo()
            .assertIsSelected()
        composeRule
            .onNodeWithTag(AwayModeTestTags.EXCLUSION_INPUT)
            .performScrollTo()
            .assertTextContains("+14155550123")
    }

    @Test
    fun `auto reply subscreen guards back navigation for unsaved drafts and clears after save or add`() {
        var awayState by mutableStateOf(
            AwayModeSettings(
                isEnabled = true,
                carrierCostAcknowledged = true,
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState =
                        SettingsUiState(
                            installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                            isSmsRoleHeld = true,
                            isNotificationsGranted = true,
                            awayModeSettings = awayState,
                        ),
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onSaveAwayModePresetMessage = { preset, text ->
                        awayState = awayState.copy(presetMessages = awayState.presetMessages + (preset to text.trim()))
                    },
                    onAddAwayModeDoNotReplyExclusion = { number ->
                        awayState = awayState.copy(doNotReplyExclusions = awayState.doNotReplyExclusions + number)
                    },
                )
            }
        }

        // Open Messaging -> Auto-Reply
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_MESSAGING)
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_AUTO_REPLY).performClick()
        composeRule.waitForIdle()

        // Clean state navigates back without dialog
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SUBSCREEN_BACK_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.BACK_DISCARD_DIALOG).assertDoesNotExist()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_AUTO_REPLY).performClick()
        composeRule.waitForIdle()

        // Dirty message draft blocks top-bar Back and system Back until saved
        composeRule.scrollToSettingsTag(AwayModeTestTags.MESSAGE_INPUT).performTextClearance()
        composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT).performTextInput("Custom away message")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SUBSCREEN_BACK_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.BACK_DISCARD_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.BACK_DISCARD_KEEP_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.activityRule.scenario.onActivity { activity ->
            activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.BACK_DISCARD_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.BACK_DISCARD_KEEP_BUTTON).performClick()
        composeRule.waitForIdle()

        // Saving clears dirty flag so Back succeeds without prompt
        composeRule.scrollToSettingsTag(AwayModeTestTags.MESSAGE_SAVE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SUBSCREEN_BACK_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.BACK_DISCARD_DIALOG).assertDoesNotExist()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_AUTO_REPLY).performClick()
        composeRule.waitForIdle()

        // Dirty exclusion draft blocks Back until added, and Discard exits cleanly
        composeRule.scrollToSettingsTag(AwayModeTestTags.EXCLUSION_INPUT).performTextInput("+14155550188")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SUBSCREEN_BACK_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.BACK_DISCARD_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.BACK_DISCARD_KEEP_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.scrollToSettingsTag(AwayModeTestTags.EXCLUSION_ADD_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SUBSCREEN_BACK_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.BACK_DISCARD_DIALOG).assertDoesNotExist()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_AUTO_REPLY).performClick()
        composeRule.waitForIdle()

        // Confirming discard on system Back returns to Messaging sub-screen
        composeRule.scrollToSettingsTag(AwayModeTestTags.EXCLUSION_INPUT).performTextInput("+14155550177")
        composeRule.waitForIdle()
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.BACK_DISCARD_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.BACK_DISCARD_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.CARD).assertDoesNotExist()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_AUTO_REPLY).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w480dp-h900dp-xxhdpi")
    fun `exclusion input is inline at 411dp 100 percent and stacks full width without overlap at 320dp 200 percent`() {
        var containerWidthDp by mutableStateOf(411.dp)
        var activeFontScale by mutableStateOf(1.0f)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = activeFontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(containerWidthDp).testTag("away_exclusions_container")) {
                        Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                            SettingsAwayModeCard(
                                settings =
                                    AwayModeSettings(
                                        isEnabled = true,
                                        carrierCostAcknowledged = true,
                                    ),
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
            }
        }
        composeRule.waitForIdle()

        // At 411dp width and 100% font scale, input remains inline beside both buttons on one row
        composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_INPUT).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_PICK_CONTACT_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_ADD_BUTTON).assertIsDisplayed()

        val inputWide = composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_INPUT).fetchSemanticsNode().boundsInRoot
        val pickWide =
            composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_PICK_CONTACT_BUTTON).fetchSemanticsNode().boundsInRoot
        val addWide =
            composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_ADD_BUTTON).fetchSemanticsNode().boundsInRoot

        assertTrue(
            "Expected pick-contact button inline to the right of input at 411dp/1.0x (input=$inputWide, pick=$pickWide)",
            pickWide.left >= inputWide.right - 1f && pickWide.top < inputWide.bottom && inputWide.top < pickWide.bottom,
        )
        assertTrue(
            "Expected Add button inline to the right of pick-contact button at 411dp/1.0x (pick=$pickWide, add=$addWide)",
            addWide.left >= pickWide.right - 1f && addWide.top < inputWide.bottom && inputWide.top < addWide.bottom,
        )

        // At 320dp width and 200% font scale, input spans full width and stacks above the buttons without overlap
        containerWidthDp = 320.dp
        activeFontScale = 2.0f
        composeRule.waitForIdle()

        val fullWidthRef =
            composeRule
                .onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT)
                .performScrollTo()
                .fetchSemanticsNode()
                .boundsInRoot
        composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_INPUT).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_PICK_CONTACT_BUTTON).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_ADD_BUTTON).performScrollTo().assertIsDisplayed()

        val containerNarrow = composeRule.onNodeWithTag("away_exclusions_container").fetchSemanticsNode().boundsInRoot
        val inputNarrow = composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_INPUT).fetchSemanticsNode().boundsInRoot
        val pickNarrow =
            composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_PICK_CONTACT_BUTTON).fetchSemanticsNode().boundsInRoot
        val addNarrow =
            composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_ADD_BUTTON).fetchSemanticsNode().boundsInRoot

        assertTrue(
            "Expected exclusion input to span full inner width at 320dp/2.0x (input=$inputNarrow, ref=$fullWidthRef)",
            inputNarrow.width >= fullWidthRef.width - 1f,
        )
        assertTrue(
            "Expected pick-contact button stacked below input without overlap (input=$inputNarrow, pick=$pickNarrow)",
            pickNarrow.top >= inputNarrow.bottom - 1f,
        )
        assertTrue(
            "Expected Add button stacked below input without overlap (input=$inputNarrow, add=$addNarrow)",
            addNarrow.top >= inputNarrow.bottom - 1f,
        )
        assertTrue(
            "Expected pick-contact and Add buttons not to overlap each other (pick=$pickNarrow, add=$addNarrow)",
            addNarrow.left >= pickNarrow.right - 1f || addNarrow.top >= pickNarrow.bottom - 1f,
        )
        assertTrue(
            "Expected controls to remain within 320dp container (container=$containerNarrow, input=$inputNarrow, add=$addNarrow)",
            inputNarrow.right <= containerNarrow.right + 1f && addNarrow.right <= containerNarrow.right + 1f,
        )
        composeRule
            .onNodeWithTag(AwayModeTestTags.EXCLUSION_PICK_CONTACT_BUTTON)
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_ADD_BUTTON).assertHeightIsAtLeast(48.dp)
    }
}
