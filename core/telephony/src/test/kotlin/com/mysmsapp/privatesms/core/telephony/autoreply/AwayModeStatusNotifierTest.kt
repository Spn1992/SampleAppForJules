package com.mysmsapp.privatesms.core.telephony.autoreply

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.AppLaunchIntentContract
import com.mysmsapp.privatesms.core.notifications.isWholeAppLocked
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class AwayModeStatusNotifierTest {
    @Test
    fun `showOrUpdate formats expiry time with localized short time formatter across locales`() {
        val originalLocale = Locale.getDefault()
        val originalTimeZone = TimeZone.getDefault()
        val utc = ZoneId.of("UTC")
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val app = ApplicationProvider.getApplicationContext<Application>()
            Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            val notificationManager = app.getSystemService(NotificationManager::class.java)
            Shadows.shadowOf(notificationManager).setNotificationsEnabled(true)

            val notifier = AndroidAwayModeStatusNotifier(app)
            val nowMs = ZonedDateTime.of(2026, 5, 15, 13, 0, 0, 0, utc).toInstant().toEpochMilli()
            val expiresAtMs = ZonedDateTime.of(2026, 5, 15, 14, 30, 0, 0, utc).toInstant().toEpochMilli()
            val settings =
                AwayModeSettings(
                    isEnabled = true,
                    activePreset = AwayModePreset.MEETING,
                    expiresAtEpochMillis = expiresAtMs,
                )

            listOf(Locale.US, Locale.GERMANY).forEach { locale ->
                Locale.setDefault(locale)
                notifier.showOrUpdate(settings = settings, nowEpochMillis = nowMs)

                val posted =
                    Shadows
                        .shadowOf(notificationManager)
                        .getNotification(AwayModeStatusNotifier.AWAY_MODE_STATUS_NOTIFICATION_ID)
                assertNotNull("Expected status notification for locale $locale", posted)
                val actualText = posted!!.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                val expectedFormattedTime =
                    Instant
                        .ofEpochMilli(expiresAtMs)
                        .atZone(utc)
                        .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale))
                val expectedText = app.getString(R.string.away_mode_notification_body_until, expectedFormattedTime)
                assertEquals("Unexpected notification text for locale $locale", expectedText, actualText)
            }
        } finally {
            Locale.setDefault(originalLocale)
            TimeZone.setDefault(originalTimeZone)
        }
    }

    @Test
    fun `showOrUpdate displays manual body when no expiry is set`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = app.getSystemService(NotificationManager::class.java)
        Shadows.shadowOf(notificationManager).setNotificationsEnabled(true)

        val notifier = AndroidAwayModeStatusNotifier(app)
        val settings =
            AwayModeSettings(
                isEnabled = true,
                activePreset = AwayModePreset.DRIVING,
                expiresAtEpochMillis = null,
            )

        notifier.showOrUpdate(settings = settings, nowEpochMillis = 1_750_000_000_000L)

        val posted =
            Shadows
                .shadowOf(notificationManager)
                .getNotification(AwayModeStatusNotifier.AWAY_MODE_STATUS_NOTIFICATION_ID)
        assertNotNull(posted)
        assertEquals(
            app.getString(R.string.away_mode_notification_body_manual),
            posted!!.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
        )
    }

    @Test
    fun `showOrUpdate uses VISIBILITY_PRIVATE and omits Turn Off action when Whole-App Lock is locked`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = app.getSystemService(NotificationManager::class.java)
        Shadows.shadowOf(notificationManager).setNotificationsEnabled(true)

        val authSessionManager =
            VaultAuthSessionManager().apply {
                setAppLockEnabled(true)
                lockSession()
            }
        assertTrue(authSessionManager.isWholeAppLocked())

        val notifier = AndroidAwayModeStatusNotifier(app, authSessionManager)
        val settings =
            AwayModeSettings(
                isEnabled = true,
                activePreset = AwayModePreset.MEETING,
                expiresAtEpochMillis = null,
            )

        notifier.showOrUpdate(settings = settings, nowEpochMillis = 1_750_000_000_000L)

        val posted =
            Shadows
                .shadowOf(notificationManager)
                .getNotification(AwayModeStatusNotifier.AWAY_MODE_STATUS_NOTIFICATION_ID)
        assertNotNull(posted)
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, posted!!.visibility)
        assertTrue(
            "Locked Away Mode notification must omit Turn Off action",
            posted.actions.isNullOrEmpty(),
        )
    }

    @Test
    fun `showOrUpdate uses VISIBILITY_PUBLIC and includes Turn Off action when Whole-App Lock is unlocked`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = app.getSystemService(NotificationManager::class.java)
        Shadows.shadowOf(notificationManager).setNotificationsEnabled(true)

        val authSessionManager = VaultAuthSessionManager()
        assertFalse(authSessionManager.isWholeAppLocked())

        val notifier = AndroidAwayModeStatusNotifier(app, authSessionManager)
        val settings =
            AwayModeSettings(
                isEnabled = true,
                activePreset = AwayModePreset.DRIVING,
                expiresAtEpochMillis = null,
            )

        notifier.showOrUpdate(settings = settings, nowEpochMillis = 1_750_000_000_000L)

        val posted =
            Shadows
                .shadowOf(notificationManager)
                .getNotification(AwayModeStatusNotifier.AWAY_MODE_STATUS_NOTIFICATION_ID)
        assertNotNull(posted)
        assertEquals(NotificationCompat.VISIBILITY_PUBLIC, posted!!.visibility)
        assertEquals(1, posted.actions?.size)
        assertEquals(
            app.getString(R.string.away_mode_notification_action_turn_off),
            posted.actions
                ?.first()
                ?.title
                ?.toString(),
        )
    }

    @Test
    fun `showOrUpdate binds contentIntent explicitly to MainActivity without launcher alias resolution`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = app.getSystemService(NotificationManager::class.java)
        Shadows.shadowOf(notificationManager).setNotificationsEnabled(true)

        val notifier = AndroidAwayModeStatusNotifier(app)
        val settings =
            AwayModeSettings(
                isEnabled = true,
                activePreset = AwayModePreset.VACATION,
                expiresAtEpochMillis = null,
            )

        notifier.showOrUpdate(settings = settings, nowEpochMillis = 1_750_000_000_000L)

        val posted =
            Shadows
                .shadowOf(notificationManager)
                .getNotification(AwayModeStatusNotifier.AWAY_MODE_STATUS_NOTIFICATION_ID)
        assertNotNull(posted)
        val contentIntent = posted!!.contentIntent
        assertNotNull("Expected Away Mode notification to include a contentIntent", contentIntent)
        val shadowPendingIntent = Shadows.shadowOf(contentIntent!!)
        assertEquals(
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            shadowPendingIntent.flags,
        )
        assertEquals(
            ComponentName(app.packageName, AppLaunchIntentContract.MAIN_ACTIVITY_CLASS_NAME),
            shadowPendingIntent.savedIntent.component,
        )
        assertEquals(
            AppLaunchIntentContract.STANDARD_LAUNCH_ACTIVITY_FLAGS,
            shadowPendingIntent.savedIntent.flags,
        )
    }
}
