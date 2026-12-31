package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotOption
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotsConfig
import com.mysmsapp.privatesms.core.notifications.NotificationShadeMuteDuration
import com.mysmsapp.privatesms.core.notifications.NotificationShadeSnoozeDuration
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1281SnoozeDurationSettingsTest {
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
    fun `SettingsExperiencePreferencesStore persists snooze duration and resets to 1h default`() =
        runBlocking {
            val store = SettingsExperiencePreferencesStore(db.appMetadataDao())
            assertEquals(
                NotificationShadeSnoozeDuration.ONE_HOUR,
                store
                    .observePreferences()
                    .first()
                    .notificationActionSlots.defaultSnoozeDuration,
            )

            val custom =
                NotificationActionSlotsConfig(
                    slot1 = NotificationActionSlotOption.REPLY,
                    slot2 = NotificationActionSlotOption.SNOOZE,
                    slot3 = NotificationActionSlotOption.MARK_AS_READ,
                    defaultSnoozeDuration = NotificationShadeSnoozeDuration.THREE_HOURS,
                )
            store.setNotificationActionSlots(custom)
            store.setNotificationShadeSnoozeDuration(NotificationShadeSnoozeDuration.THREE_HOURS)

            val persisted = store.observePreferences().first().notificationActionSlots
            assertEquals(NotificationShadeSnoozeDuration.THREE_HOURS, persisted.defaultSnoozeDuration)
            assertTrue(persisted.hasSnoozeAction)

            store.resetNotificationActionSlots()
            assertEquals(
                NotificationActionSlotsConfig.DEFAULT,
                store.observePreferences().first().notificationActionSlots,
            )
        }

    @Test
    fun `SettingsNotificationActionSlotsSection hides snooze picker by default and shows selectable pills when Snooze is assigned`() {
        var config by mutableStateOf(NotificationActionSlotsConfig.DEFAULT)
        val selectedDurations = mutableListOf<NotificationShadeSnoozeDuration>()

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsNotificationActionSlotsSection(
                        config = config,
                        onSelectSlotAction = { _, _ -> },
                        onSelectShadeMuteDuration = {},
                        onSelectShadeSnoozeDuration = { duration ->
                            selectedDurations += duration
                            config = config.copy(defaultSnoozeDuration = duration)
                        },
                        onResetToDefaults = {},
                    )
                }
            }
        }

        // Default slots do not include Snooze -> snooze duration section is hidden
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_SNOOZE_DURATION_SECTION)
            .assertDoesNotExist()

        // Assign Snooze to slot 2 -> snooze duration section appears with 1h selected by default
        composeRule.runOnUiThread {
            config =
                config.copy(
                    slot2 = NotificationActionSlotOption.SNOOZE,
                )
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_SNOOZE_DURATION_SECTION)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationShadeSnoozeDurationOption(NotificationShadeSnoozeDuration.ONE_HOUR),
            ).assertIsSelected()

        // Select 30 minutes
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationShadeSnoozeDurationOption(NotificationShadeSnoozeDuration.THIRTY_MINUTES),
            ).performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(NotificationShadeSnoozeDuration.THIRTY_MINUTES), selectedDurations)
        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationShadeSnoozeDurationOption(NotificationShadeSnoozeDuration.THIRTY_MINUTES),
            ).assertIsSelected()
    }

    @Test
    fun `SettingsHubSummaries reflects snooze-only and mute-plus-snooze durations`() {
        var snoozeOnlySummary = ""
        var muteAndSnoozeSummary = ""

        composeRule.setContent {
            MySmsTheme {
                snoozeOnlySummary =
                    SettingsHubSummaries(
                        uiState =
                            SettingsUiState(
                                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                                notificationActionSlots =
                                    NotificationActionSlotsConfig(
                                        slot1 = NotificationActionSlotOption.REPLY,
                                        slot2 = NotificationActionSlotOption.SNOOZE,
                                        slot3 = NotificationActionSlotOption.DELETE,
                                        defaultSnoozeDuration = NotificationShadeSnoozeDuration.THREE_HOURS,
                                    ),
                            ),
                    ).notificationActionButtons

                muteAndSnoozeSummary =
                    SettingsHubSummaries(
                        uiState =
                            SettingsUiState(
                                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                                notificationActionSlots =
                                    NotificationActionSlotsConfig(
                                        slot1 = NotificationActionSlotOption.MUTE,
                                        slot2 = NotificationActionSlotOption.SNOOZE,
                                        slot3 = NotificationActionSlotOption.DELETE,
                                        defaultMuteDuration = NotificationShadeMuteDuration.TWO_HOURS,
                                        defaultSnoozeDuration = NotificationShadeSnoozeDuration.FIFTEEN_MINUTES,
                                    ),
                            ),
                    ).notificationActionButtons
            }
        }
        composeRule.waitForIdle()

        assertTrue(
            "Expected Snooze: 3 hours in '$snoozeOnlySummary'",
            snoozeOnlySummary.contains("Snooze: 3 hours"),
        )
        assertTrue(
            "Expected Mute: 2 hours and Snooze: 15 minutes in '$muteAndSnoozeSummary'",
            muteAndSnoozeSummary.contains("Mute: 2 hours") &&
                muteAndSnoozeSummary.contains("Snooze: 15 minutes"),
        )
    }
}
