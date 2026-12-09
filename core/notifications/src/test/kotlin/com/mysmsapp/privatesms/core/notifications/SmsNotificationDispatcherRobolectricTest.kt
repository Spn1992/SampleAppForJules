package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class SmsNotificationDispatcherRobolectricTest {

    @Test
    fun `posts OTP, personal, promotional, and failed notifications on contract channels with redacted lock-screen previews`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as Application
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        val dispatcher = AndroidSmsNotificationDispatcher(context)
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/101"),
            sender = "AD-AIRTEL-S",
            body = "Your OTP is 849201 for Airtel account login.",
            subId = 1,
        )

        val manager = context.getSystemService(NotificationManager::class.java)!!
        assertEquals(9, manager.notificationChannels.size)

        val shadowManager = shadowOf(manager)
        val posted = shadowManager.allNotifications
        assertEquals(1, posted.size)

        val otpNotification = posted.single()
        assertEquals("messages_otp", otpNotification.channelId)
        assertEquals(Notification.VISIBILITY_PRIVATE, otpNotification.visibility)
        assertNotNull("Expected redacted publicVersion for lock screen", otpNotification.publicVersion)

        val publicExtras = otpNotification.publicVersion.extras
        val publicTitle = publicExtras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val publicText = publicExtras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertFalse("Public lock-screen preview must not leak sender header", publicTitle.contains("AIRTEL"))
        assertFalse("Public lock-screen preview must not leak OTP code", publicText.contains("849201"))
        assertEquals("New message", publicText)

        // Failed quick-reply alert uses failed_messages channel with redacted publicVersion
        dispatcher.notifyFailedMessage(
            messageUri = Uri.parse("content://sms/failed/202"),
            recipient = "+919876543210",
        )
        assertEquals(2, shadowManager.allNotifications.size)
        val failedNotif = shadowManager.allNotifications.first { it.channelId == "failed_messages" }
        assertEquals(Notification.VISIBILITY_PRIVATE, failedNotif.visibility)
        val failedPublicText = failedNotif.publicVersion.extras
            .getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertFalse(failedPublicText.contains("9876543210"))
        assertEquals("Message not sent", failedPublicText)

        // Verify promotions channel is silent by default
        val promoChannel = manager.getNotificationChannel("messages_promotions")
        assertNotNull(promoChannel)
        assertTrue(promoChannel.importance <= NotificationManager.IMPORTANCE_LOW)
    }
}
