package com.mysmsapp.privatesms.feature.settings

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.notifications.NotificationChannelSupport
import com.mysmsapp.privatesms.core.notifications.SimSlotChannelDescriptor
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN51PerSimAndAskEveryTimeSettingsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    private val sim1 =
        ActiveSimSlot(
            subscriptionId = 1,
            simSlotIndex = 0,
            carrierName = "Jio",
            displayName = "Jio 4G",
            isDefaultSms = true,
        )
    private val sim2 =
        ActiveSimSlot(
            subscriptionId = 2,
            simSlotIndex = 1,
            carrierName = "Airtel",
            displayName = "Airtel",
            isDefaultSms = false,
        )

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
    fun `SettingsExperiencePreferencesStore persists per-SIM channels and Ask every time flags`() =
        runBlocking {
            val store = SettingsExperiencePreferencesStore(db.appMetadataDao())

            val defaults = store.observePreferences().first()
            assertFalse(defaults.perSimNotificationChannelsEnabled)
            assertFalse(defaults.askSimEveryTimeEnabled)

            store.setPerSimNotificationChannelsEnabled(true)
            store.setAskSimEveryTimeEnabled(true)
            val enabled = store.observePreferences().first()
            assertTrue(enabled.perSimNotificationChannelsEnabled)
            assertTrue(enabled.askSimEveryTimeEnabled)

            store.setPerSimNotificationChannelsEnabled(false)
            store.setAskSimEveryTimeEnabled(false)
            val disabled = store.observePreferences().first()
            assertFalse(disabled.perSimNotificationChannelsEnabled)
            assertFalse(disabled.askSimEveryTimeEnabled)
        }

    @Test
    fun `NotificationChannelStatusReader reads live alerting and muted status for SIM slot channels`() {
        NotificationChannelSupport.ensureSimSlotChannelsRegistered(
            context = context,
            slots =
                listOf(
                    SimSlotChannelDescriptor(slotNumber = 1, carrierLabel = "Jio"),
                    SimSlotChannelDescriptor(slotNumber = 2, carrierLabel = "Airtel"),
                ),
        )
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("messages_sim_slot_2", "SIM 2 · Airtel", NotificationManager.IMPORTANCE_NONE),
        )

        val statuses = NotificationChannelStatusReader.readSimSlotChannels(context, listOf(sim2, sim1))

        assertEquals(2, statuses.size)
        assertEquals("messages_sim_slot_1", statuses[0].channelId)
        assertEquals("SIM 1 · Jio", statuses[0].title)
        assertEquals("Alerting", statuses[0].statusLabel)
        assertFalse(statuses[0].isMuted)

        assertEquals("messages_sim_slot_2", statuses[1].channelId)
        assertEquals("SIM 2 · Airtel", statuses[1].title)
        assertEquals("Muted", statuses[1].statusLabel)
        assertTrue(statuses[1].isMuted)
    }

    @Test
    fun `SettingsNotificationsCard displays per-SIM slot channels and opens system channel settings on tap`() {
        var toggledTo: Boolean? = null
        var openedChannelId: String? = null
        val simChannels =
            listOf(
                NotificationChannelStatus(
                    channelId = "messages_sim_slot_1",
                    title = "SIM 1 · Jio",
                    statusLabel = "Alerting",
                    isMuted = false,
                ),
                NotificationChannelStatus(
                    channelId = "messages_sim_slot_2",
                    title = "SIM 2 · Airtel",
                    statusLabel = "Muted",
                    isMuted = true,
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsNotificationsCard(
                        isNotificationsGranted = true,
                        channels = NotificationChannelStatusReader.defaultChannels(),
                        onOpenAppNotificationSettings = {},
                        onOpenChannelSettings = { openedChannelId = it },
                        perSimNotificationChannelsEnabled = true,
                        simNotificationChannels = simChannels,
                        onTogglePerSimNotificationChannels = { toggledTo = it },
                    )
                }
            }
        }

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_PER_SIM_NOTIFICATION_CHANNELS_SWITCH)
            .performScrollTo()
            .assertIsOn()
            .performClick()
        assertEquals(false, toggledTo)

        composeRule
            .onNodeWithTag(SettingsTestTags.notificationChannelRow("messages_sim_slot_2"))
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals("messages_sim_slot_2", openedChannelId)

        val intent =
            SettingsNotificationIntentFactory.buildChannelNotificationSettingsIntent(
                packageName = context.packageName,
                channelId = openedChannelId!!,
            )
        assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, intent.action)
        assertEquals("messages_sim_slot_2", intent.getStringExtra(Settings.EXTRA_CHANNEL_ID))
    }

    @Test
    fun `SettingsAskSimEveryTimeCard toggles cleanly and meets 48dp touch target`() {
        var toggledValue: Boolean? = null

        composeRule.setContent {
            MySmsTheme {
                SettingsAskSimEveryTimeCard(
                    enabled = false,
                    onToggleEnabled = { toggledValue = it },
                )
            }
        }

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_ASK_SIM_EVERY_TIME_CARD)
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Ask which SIM before sending")
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_ASK_SIM_EVERY_TIME_SWITCH)
            .assertHeightIsAtLeast(48.dp)
            .assertIsOff()
            .performClick()
        assertEquals(true, toggledValue)
    }
}
