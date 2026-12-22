package com.mysmsapp.privatesms

import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ActivityLaunchResult
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class SafeIntentAndClipboardWiringTest {
    private fun appContext(): Context = ApplicationProvider.getApplicationContext()

    @Test
    fun copyConversationMessageWithFeedback_returnsFailureMessageWhenClipboardFails() {
        val base = appContext()
        val failingClipboard = mockk<ClipboardManager>()
        every { failingClipboard.setPrimaryClip(any()) } throws SecurityException("Clipboard blocked")
        val restrictedContext =
            object : ContextWrapper(base) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) failingClipboard else super.getSystemService(name)
            }

        val messageFeedback =
            copyConversationMessageWithFeedback(
                context = restrictedContext,
                messageBody = "Hello world",
                isOtp = false,
                otpClipboardAutoClearSeconds = 0,
            )
        val otpFeedback =
            copyConversationOtpWithFeedback(
                context = restrictedContext,
                otpCode = "123456",
                otpClipboardAutoClearSeconds = 30,
            )

        assertEquals(base.getString(R.string.inbox_feedback_copy_failed), messageFeedback)
        assertEquals(base.getString(R.string.inbox_feedback_copy_failed), otpFeedback)
    }

    @Test
    fun copyConversationMessageAndOtpWithFeedback_returnCopiedOnSuccess() {
        val base = appContext()

        val messageFeedback =
            copyConversationMessageWithFeedback(
                context = base,
                messageBody = "Plain text",
                isOtp = false,
                otpClipboardAutoClearSeconds = 0,
            )
        val otpFeedback =
            copyConversationOtpWithFeedback(
                context = base,
                otpCode = "654321",
                otpClipboardAutoClearSeconds = 0,
            )

        assertEquals(base.getString(R.string.inbox_feedback_message_copied), messageFeedback)
        assertEquals(base.getString(R.string.inbox_feedback_code_copied), otpFeedback)
    }

    @Test
    fun openAppSystemNotificationSettings_fallsBackToAppInfoAndReportsUnavailable() {
        val base = appContext()
        val launchedActions = mutableListOf<String?>()

        val fallbackContext =
            object : ContextWrapper(base) {
                override fun startActivity(intent: Intent?) {
                    launchedActions += intent?.action
                    if (intent?.action == Settings.ACTION_APP_NOTIFICATION_SETTINGS) {
                        throw ActivityNotFoundException("Notification settings missing")
                    }
                }
            }
        val fallbackResult = openAppSystemNotificationSettings(fallbackContext)
        assertEquals(ActivityLaunchResult.LaunchedFallback, fallbackResult)
        assertTrue(fallbackResult.isSuccess)
        assertEquals(
            listOf(Settings.ACTION_APP_NOTIFICATION_SETTINGS, Settings.ACTION_APPLICATION_DETAILS_SETTINGS),
            launchedActions,
        )

        val unavailableContext =
            object : ContextWrapper(base) {
                override fun startActivity(intent: Intent?): Unit = throw ActivityNotFoundException("No settings handler")
            }
        val unavailableResult = openAppSystemNotificationSettings(unavailableContext)
        assertEquals(ActivityLaunchResult.Unavailable, unavailableResult)
        assertFalse(unavailableResult.isSuccess)
    }

    @Test
    fun startBubbleMainActivityHandoff_returnsTypedResultOnSuccessAndFailure() {
        val base = appContext()
        val intent = Intent(base, MainActivity::class.java)

        val successContext =
            object : ContextWrapper(base) {
                override fun startActivity(intent: Intent?) = Unit
            }
        assertEquals(ActivityLaunchResult.LaunchedPrimary, startBubbleMainActivityHandoff(successContext, intent))

        val unavailableContext =
            object : ContextWrapper(base) {
                override fun startActivity(intent: Intent?): Unit = throw ActivityNotFoundException("No activity")
            }
        assertEquals(ActivityLaunchResult.Unavailable, startBubbleMainActivityHandoff(unavailableContext, intent))

        val deniedContext =
            object : ContextWrapper(base) {
                override fun startActivity(intent: Intent?): Unit = throw SecurityException("Blocked")
            }
        assertEquals(ActivityLaunchResult.SecurityDenied, startBubbleMainActivityHandoff(deniedContext, intent))
    }
}
