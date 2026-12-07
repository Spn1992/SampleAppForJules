package com.mysmsapp.privatesms.core.notifications

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.S_V2])
class SmsNotificationPosterTest {

    @Test
    fun `registers NotificationChannelsContract channels and posts incoming and failure notifications with lockscreen redaction`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val poster = AndroidSmsNotificationPoster(context)
        val manager = context.getSystemService(NotificationManager::class.java)

        poster.ensureChannelsRegistered()

        NotificationChannelsContract.allChannels.forEach { spec ->
            val channel = manager.getNotificationChannel(spec.channelId)
            assertNotNull("Expected channel ${spec.channelId}", channel)
            assertEquals(Notification.VISIBILITY_PRIVATE, channel.lockscreenVisibility)
        }

        assertTrue(
            poster.postIncomingMessageNotification(
                notificationId = 1001,
                senderTitle = "AD-SBIINB-T",
                previewText = "OTP for netbanking transfer",
                category = MessageCategory.TRANSACTIONS,
                isOtp = true,
            ),
        )
        assertTrue(
            poster.postFailureNotification(
                notificationId = 2002,
                title = "MMS download pending",
                detail = "Waiting for mobile data to download MMS attachment",
            ),
        )

        val shadowManager = shadowOf(manager)
        val otpNotif = shadowManager.getNotification(1001)
        val failNotif = shadowManager.getNotification(2002)

        assertNotNull(otpNotif)
        assertEquals("messages_otp", otpNotif.channelId)
        assertEquals(Notification.VISIBILITY_PRIVATE, otpNotif.visibility)
        assertNotNull(otpNotif.publicVersion)

        assertNotNull(failNotif)
        assertEquals("failed_messages", failNotif.channelId)
    }
}
