package com.mysmsapp.privatesms.feature.settings

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.O])
class SettingsNotificationAndRulesModelsTest {
    @Test
    fun `readChannels maps live NotificationManager channel importance levels`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(NotificationManager::class.java)!!
        manager.createNotificationChannel(
            NotificationChannel(
                NotificationChannelStatusReader.CHANNEL_PERSONAL,
                "Personal Messages",
                NotificationManager.IMPORTANCE_HIGH,
            ),
        )
        manager.createNotificationChannel(
            NotificationChannel(
                NotificationChannelStatusReader.CHANNEL_TRANSACTIONS,
                "Transactions",
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        manager.createNotificationChannel(
            NotificationChannel(
                NotificationChannelStatusReader.CHANNEL_OTP,
                "OTP",
                NotificationManager.IMPORTANCE_NONE,
            ),
        )

        val statuses = NotificationChannelStatusReader.readChannels(context).associateBy { it.channelId }
        assertEquals("Alerting", statuses[NotificationChannelStatusReader.CHANNEL_PERSONAL]?.statusLabel)
        assertFalse(statuses[NotificationChannelStatusReader.CHANNEL_PERSONAL]!!.isMuted)
        assertEquals("Silent", statuses[NotificationChannelStatusReader.CHANNEL_TRANSACTIONS]?.statusLabel)
        assertFalse(statuses[NotificationChannelStatusReader.CHANNEL_TRANSACTIONS]!!.isMuted)
        assertEquals("Muted", statuses[NotificationChannelStatusReader.CHANNEL_OTP]?.statusLabel)
        assertTrue(statuses[NotificationChannelStatusReader.CHANNEL_OTP]!!.isMuted)
        // Missing promotions channel falls back to its default Silent status.
        assertEquals("Silent", statuses[NotificationChannelStatusReader.CHANNEL_PROMOTIONS]?.statusLabel)
        assertFalse(statuses[NotificationChannelStatusReader.CHANNEL_PROMOTIONS]!!.isMuted)
    }

    @Test
    fun `SettingsNotificationIntentFactory builds app and channel notification settings intents`() {
        val pkg = "com.mysmsapp.privatesms"
        val appIntent = SettingsNotificationIntentFactory.buildAppNotificationSettingsIntent(pkg)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, appIntent.action)
        assertEquals(pkg, appIntent.getStringExtra(Settings.EXTRA_APP_PACKAGE))
        assertTrue((appIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)

        val channelIntent =
            SettingsNotificationIntentFactory.buildChannelNotificationSettingsIntent(
                packageName = pkg,
                channelId = NotificationChannelStatusReader.CHANNEL_OTP,
            )
        assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, channelIntent.action)
        assertEquals(pkg, channelIntent.getStringExtra(Settings.EXTRA_APP_PACKAGE))
        assertEquals(
            NotificationChannelStatusReader.CHANNEL_OTP,
            channelIntent.getStringExtra(Settings.EXTRA_CHANNEL_ID),
        )
        assertTrue((channelIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
    }
}
