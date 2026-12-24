package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotOption
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotsConfig
import com.mysmsapp.privatesms.core.notifications.NotificationShadeMuteDuration
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
    fun `SettingsNotificationsCard displays three action slots, mute duration presets, and reset control`() {
        var selectedSlotUpdate: Pair<Int, NotificationActionSlotOption>? = null
        var selectedDurationUpdate: NotificationShadeMuteDuration? = null
        var resetClicked = false

        val initialConfig = NotificationActionSlotsConfig.DEFAULT

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsNotificationsCard(
                        isNotificationsGranted = true,
                        channels = emptyList(),
                        onOpenAppNotificationSettings = {},
                        onOpenChannelSettings = {},
                        notificationActionSlots = initialConfig,
                        onSelectNotificationActionSlot = { slotIndex, action ->
                            selectedSlotUpdate = slotIndex to action
                        },
                        onSelectNotificationShadeMuteDuration = { duration ->
                            selectedDurationUpdate = duration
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

        assertDefaultNotificationSlotSelections()

        // Tapping Mute on Slot 3 and 8 hours mute duration fires callbacks.
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotOption(2, NotificationActionSlotOption.MUTE))
            .performScrollTo()
            .performClick()
        assertEquals(2 to NotificationActionSlotOption.MUTE, selectedSlotUpdate)

        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationShadeMuteDurationOption(NotificationShadeMuteDuration.EIGHT_HOURS),
            ).performScrollTo()
            .performClick()
        assertEquals(NotificationShadeMuteDuration.EIGHT_HOURS, selectedDurationUpdate)
        assertEquals(false, resetClicked)
    }

    private fun assertDefaultNotificationSlotSelections() {
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotOption(0, NotificationActionSlotOption.REPLY))
            .performScrollTo()
            .assertIsSelected()
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotOption(1, NotificationActionSlotOption.MARK_AS_READ))
            .performScrollTo()
            .assertIsSelected()
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotOption(2, NotificationActionSlotOption.DELETE))
            .performScrollTo()
            .assertIsSelected()
        composeRule
            .onNodeWithTag(SettingsTestTags.notificationShadeMuteDurationOption(NotificationShadeMuteDuration.ONE_HOUR))
            .performScrollTo()
            .assertIsSelected()
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_RESET_BUTTON)
            .performScrollTo()
            .assertIsNotEnabled()
    }

    @Test
    fun `Reset button is enabled when slots or mute duration differ from defaults`() {
        var resetClicked = false
        val customized =
            NotificationActionSlotsConfig.DEFAULT.withSlot(2, NotificationActionSlotOption.MUTE)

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
}
