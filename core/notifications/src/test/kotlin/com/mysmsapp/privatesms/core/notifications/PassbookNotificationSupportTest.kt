package com.mysmsapp.privatesms.core.notifications

import android.app.Application
import android.app.Notification
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PassbookNotificationSupportTest {
    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app.packageManager).addResolveInfoForIntent(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app.packageName),
            ResolveInfo().apply {
                activityInfo =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = "com.mysmsapp.privatesms.MainActivity"
                    }
            },
        )
    }

    @Test
    fun `stableNotificationId stays within baseId plus span including Int MIN_VALUE hashCode`() {
        val baseId = 68_000
        val span = 10_000
        // "polygenelubricants" has hashCode() == Int.MIN_VALUE in Java/Kotlin.
        assertEquals(Int.MIN_VALUE, "polygenelubricants".hashCode())
        val minValueId = PassbookNotificationSupport.stableNotificationId("polygenelubricants", baseId, span)
        assertTrue("Expected ID in [$baseId, ${baseId + span}), got $minValueId", minValueId in baseId until (baseId + span))

        listOf("", "detected:netflix", "OVERALL:2026-12", "CATEGORY:FOOD_AND_DINING:2026-12").forEach { key ->
            val id = PassbookNotificationSupport.stableNotificationId(key, baseId, span)
            assertTrue("Expected ID in [$baseId, ${baseId + span}), got $id for $key", id in baseId until (baseId + span))
            assertEquals(id, PassbookNotificationSupport.stableNotificationId(key, baseId, span))
        }
    }

    @Test
    fun `buildPrivatePassbookReminderNotification sets VISIBILITY_PRIVATE, redacted publicVersion, and Passbook intent`() {
        val notification =
            PassbookNotificationSupport.buildPrivatePassbookReminderNotification(
                context = app,
                channelId = ScheduleNotificationHelper.CHANNEL_BILLS,
                notificationId = 12_345,
                contentTitle = "Netflix renews in 2 days",
                contentBody = "₹649 due soon",
                redactedTitle = "Upcoming renewal",
                redactedBody = "Open Passbook to review.",
            )

        assertEquals(ScheduleNotificationHelper.CHANNEL_BILLS, notification.channelId)
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, notification.visibility)
        assertEquals(NotificationCompat.CATEGORY_REMINDER, notification.category)
        assertEquals("Netflix renews in 2 days", notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertEquals("₹649 due soon", notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())

        val publicVersion = notification.publicVersion
        assertNotNull(publicVersion)
        assertEquals(NotificationCompat.VISIBILITY_PUBLIC, publicVersion!!.visibility)
        val publicTitle =
            publicVersion.extras
                .getCharSequence(Notification.EXTRA_TITLE)
                ?.toString()
                .orEmpty()
        val publicBody =
            publicVersion.extras
                .getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                .orEmpty()
        assertEquals("Upcoming renewal", publicTitle)
        assertEquals("Open Passbook to review.", publicBody)
        assertFalse(publicTitle.contains("Netflix"))
        assertFalse(publicBody.contains("649"))

        val launchIntent = shadowOf(notification.contentIntent).savedIntent
        assertEquals(
            NotificationActionContract.DESTINATION_PASSBOOK,
            launchIntent.getStringExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
        )
    }
}
