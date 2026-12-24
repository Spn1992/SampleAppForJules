package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotOption
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotsConfig
import com.mysmsapp.privatesms.core.notifications.NotificationShadeMuteDuration
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationActionSlotsSettingsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `SettingsExperiencePreferencesStore persists custom slots, mute duration, and resets to defaults`() =
        runBlocking {
            val store = SettingsExperiencePreferencesStore(db.appMetadataDao())

            val defaults = store.observePreferences().first().notificationActionSlots
            assertEquals(NotificationActionSlotsConfig.DEFAULT, defaults)

            val custom =
                NotificationActionSlotsConfig(
                    slot1 = NotificationActionSlotOption.REPLY,
                    slot2 = NotificationActionSlotOption.ARCHIVE,
                    slot3 = NotificationActionSlotOption.MUTE,
                    defaultMuteDuration = NotificationShadeMuteDuration.EIGHT_HOURS,
                )
            store.setNotificationActionSlots(custom)
            store.setNotificationShadeMuteDuration(NotificationShadeMuteDuration.EIGHT_HOURS)

            val persisted = store.observePreferences().first().notificationActionSlots
            assertEquals(custom, persisted)

            store.resetNotificationActionSlots()
            val reset = store.observePreferences().first().notificationActionSlots
            assertEquals(NotificationActionSlotsConfig.DEFAULT, reset)
        }

    @Test
    fun `SettingsNotificationsCard renders live preview, compact slot rows, picker bottom sheet, and conditional mute duration`() {
        var config by mutableStateOf(NotificationActionSlotsConfig.DEFAULT)
        var selectedDurationUpdate: NotificationShadeMuteDuration? = null
        var resetClicked = false

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsNotificationsCard(
                        isNotificationsGranted = true,
                        channels = emptyList(),
                        onOpenAppNotificationSettings = {},
                        onOpenChannelSettings = {},
                        notificationActionSlots = config,
                        onSelectNotificationActionSlot = { slotIndex, action ->
                            config = config.assignSlot(slotIndex, action).config
                        },
                        onSelectNotificationShadeMuteDuration = { duration ->
                            selectedDurationUpdate = duration
                            config = config.copy(defaultMuteDuration = duration)
                        },
                        onResetNotificationActionSlots = { resetClicked = true },
                    )
                }
            }
        }

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_SECTION)
            .performScrollTo()
            .assertIsDisplayed()

        assertDefaultPreviewAndSlotRows()
        assignMuteToSlotThreeAndVerifyMuteDuration()
        assertEquals(NotificationShadeMuteDuration.EIGHT_HOURS, selectedDurationUpdate)
        assertEquals(false, resetClicked)
    }

    private fun assignMuteToSlotThreeAndVerifyMuteDuration() {
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotRow(2))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_PICKER_SHEET)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotOption(2, NotificationActionSlotOption.DELETE))
            .assertIsSelected()
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotOption(2, NotificationActionSlotOption.MUTE))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_PICKER_SHEET)
            .assertDoesNotExist()
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionPreviewButton(2, NotificationActionSlotOption.MUTE))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_MUTE_DURATION_SECTION)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationShadeMuteDurationOption(NotificationShadeMuteDuration.EIGHT_HOURS),
            ).performScrollTo()
            .performClick()
    }

    private fun assertDefaultPreviewAndSlotRows() {
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_PREVIEW_CARD)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionPreviewButton(0, NotificationActionSlotOption.REPLY))
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationActionPreviewButton(1, NotificationActionSlotOption.MARK_AS_READ),
            ).assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionPreviewButton(2, NotificationActionSlotOption.DELETE))
            .assertIsDisplayed()

        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotRow(0))
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Reply", substring = true)
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotRow(1))
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Mark as read", substring = true)
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotRow(2))
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Delete", substring = true)
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_PICKER_SHEET)
            .assertDoesNotExist()

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_MUTE_DURATION_SECTION)
            .assertDoesNotExist()
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationShadeMuteDurationOption(NotificationShadeMuteDuration.ONE_HOUR),
            ).assertDoesNotExist()
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_RESET_BUTTON)
            .performScrollTo()
            .assertIsNotEnabled()
    }

    @Test
    fun `Slot picker shows swap indicator for options on other slots and updates preview on swap`() {
        var config by mutableStateOf(NotificationActionSlotsConfig.DEFAULT)

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsNotificationActionSlotsSection(
                        config = config,
                        onSelectSlotAction = { slotIndex, action ->
                            config = config.assignSlot(slotIndex, action).config
                        },
                        onSelectShadeMuteDuration = {},
                        onResetToDefaults = {},
                    )
                }
            }
        }

        // Tap Button 1 -> Mark as read (on Button 2) and Delete (on Button 3) show swap indicators.
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotRow(0))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationActionSlotSwapIndicator(NotificationActionSlotOption.MARK_AS_READ),
                useUnmergedTree = true,
            ).assertIsDisplayed()
            .assertTextContains("Button 2", substring = true)
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationActionSlotSwapIndicator(NotificationActionSlotOption.DELETE),
                useUnmergedTree = true,
            ).assertIsDisplayed()
            .assertTextContains("Button 3", substring = true)
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationActionSlotSwapIndicator(NotificationActionSlotOption.REPLY),
                useUnmergedTree = true,
            ).assertDoesNotExist()

        // Selecting Mark as read swaps Button 1 and Button 2 and updates the live preview.
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotOption(0, NotificationActionSlotOption.MARK_AS_READ))
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationActionPreviewButton(0, NotificationActionSlotOption.MARK_AS_READ),
            ).performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionPreviewButton(1, NotificationActionSlotOption.REPLY))
            .assertIsDisplayed()
    }

    @Test
    fun `Live preview omits NONE slots and hides mute duration when Mute is cleared`() {
        val configWithNone =
            NotificationActionSlotsConfig(
                slot1 = NotificationActionSlotOption.REPLY,
                slot2 = NotificationActionSlotOption.NONE,
                slot3 = NotificationActionSlotOption.ARCHIVE,
            )

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsNotificationActionSlotsSection(
                        config = configWithNone,
                        onSelectSlotAction = { _, _ -> },
                        onSelectShadeMuteDuration = {},
                        onResetToDefaults = {},
                    )
                }
            }
        }

        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionPreviewButton(0, NotificationActionSlotOption.REPLY))
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionPreviewButton(1, NotificationActionSlotOption.NONE))
            .assertDoesNotExist()
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionPreviewButton(2, NotificationActionSlotOption.ARCHIVE))
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_MUTE_DURATION_SECTION)
            .assertDoesNotExist()
    }

    @Test
    fun `Reset button is enabled when slots or mute duration differ from defaults`() {
        var resetClicked = false
        val customized =
            NotificationActionSlotsConfig.DEFAULT.assignSlot(2, NotificationActionSlotOption.MUTE).config

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsNotificationActionSlotsSection(
                        config = customized,
                        onSelectSlotAction = { _, _ -> },
                        onSelectShadeMuteDuration = {},
                        onResetToDefaults = { resetClicked = true },
                    )
                }
            }
        }

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_RESET_BUTTON)
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        assertEquals(true, resetClicked)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `SettingsViewModel emits swap-specific snackbar on swap and single-slot snackbar otherwise`() =
        runTest {
            val viewModel = createSettingsViewModel(UnconfinedTestDispatcher(testScheduler))

            // Non-swap update: Button 3 -> Mute
            viewModel.onSelectNotificationActionSlot(2, NotificationActionSlotOption.MUTE)
            val nonSwapMessage =
                viewModel.uiState.value.snackbarEvent
                    ?.message
            assertNotNull(nonSwapMessage)
            assertEquals("Notification button 3 set to Mute.", nonSwapMessage)

            // Swap update: Button 1 (Reply) -> Mark as read (currently on Button 2)
            viewModel.onSelectNotificationActionSlot(0, NotificationActionSlotOption.MARK_AS_READ)
            val swapMessage =
                viewModel.uiState.value.snackbarEvent
                    ?.message
            assertNotNull(swapMessage)
            assertTrue(
                "Expected swap snackbar naming Button 1 and Button 2, got: $swapMessage",
                swapMessage!!.contains("Button 1") &&
                    swapMessage.contains("Mark as read") &&
                    swapMessage.contains("Button 2") &&
                    swapMessage.contains("Reply"),
            )
            assertEquals(
                listOf(
                    NotificationActionSlotOption.MARK_AS_READ,
                    NotificationActionSlotOption.REPLY,
                    NotificationActionSlotOption.MUTE,
                ),
                viewModel.uiState.value.notificationActionSlots.orderedSlots,
            )
        }

    private fun createSettingsViewModel(ioDispatcher: kotlinx.coroutines.CoroutineDispatcher): SettingsViewModel {
        val onboarding =
            object : OnboardingStateStore {
                private val state = MutableStateFlow(OnboardingCompletionState.Completed)
                override val completionState: StateFlow<OnboardingCompletionState> = state

                override fun completionStateSync(): OnboardingCompletionState = state.value

                override suspend fun markOnboardingCompleted() {
                    state.value = OnboardingCompletionState.Completed
                }

                override suspend fun resetOnboarding() = Unit
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = "com.mysmsapp.privatesms"
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent("test.ROLE_SMS")

                override fun createAppInfoSettingsIntent(): Intent = Intent("test.APP_INFO")
            }
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = onboarding,
                smsRoleController = roleController,
                accessGuard = TelephonyAccessGuard(onboarding, roleController),
                inboxCounter =
                    object : TelephonyInboxCounter {
                        override suspend fun countInboxMessagesReadOnly(): Int = 0
                    },
                ioDispatcher = ioDispatcher,
            )
        val detector =
            object : InstallSourceDetector {
                override fun classifyInstallSource(): InstallSourceClassification =
                    InstallSourceClassification.fromApi33InstallSource(34, 1)

                override fun detectOemSkin(): OemSkin = OemSkin.SAMSUNG
            }
        return SettingsViewModel(
            context = context,
            installSourceDetector = detector,
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
            settingsExperiencePreferencesStore = SettingsExperiencePreferencesStore(db.appMetadataDao()),
        )
    }
}
