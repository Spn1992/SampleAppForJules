package com.mysmsapp.privatesms

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.SensitiveClipboardCopier
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveASecurityAndOtpTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description?) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val info =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `SensitiveClipboardCopier marks OTP clip with EXTRA_IS_SENSITIVE on API 33 plus`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val copied = SensitiveClipboardCopier.copyOtp(context = context, otpCode = "482915")
        assertTrue(copied)

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip
        assertEquals("482915", clip?.getItemAt(0)?.text?.toString())
        assertTrue(clip?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
    }

    @Test
    fun `deriveRecentOtpItems includes only OTP threads within 10 minute window and excludes false positives`() {
        val now = 1_750_000_000_000L
        val threads =
            listOf(
                otpThread("t1", "HDFC Bank", "Your HDFC Bank OTP is 482915. Valid for 5 mins.", now - 60_000L),
                otpThread("t2", "Old Bank", "Your OTP is 999888.", now - RECENT_OTP_WINDOW_MILLIS - 1_000L),
                otpThread("t3", "Debit Alert", "Rs 4500.00 debited from A/c XX4829 on 14/06/2026", now - 30_000L),
            )

        val recent = deriveRecentOtpItems(threads = threads, nowEpochMs = now)
        assertEquals(1, recent.size)
        assertEquals("t1", recent.first().threadKey)
        assertEquals("482915", recent.first().code)
    }

    @Test
    fun `InboxHomeScreen renders Recent OTPs strip with FlagSecure and copies sensitively`() {
        val now = System.currentTimeMillis()
        val openedThreads = mutableListOf<String>()
        val threads =
            listOf(
                otpThread("otp:1", "HDFC Bank", "Your HDFC Bank OTP is 482915. Valid for 5 mins.", now - 45_000L),
                otpThread("otp:2", "Google", "G-604219 is your Google verification code.", now - 120_000L),
                InboxThreadSummary(
                    threadKey = "personal:1",
                    threadId = 3L,
                    senderAddress = "+919820144110",
                    displayTitle = "Aarav",
                    avatarInitials = "AA",
                    snippet = "See you at lunch!",
                    timestampEpochMs = now - 300_000L,
                    formattedTimestamp = "10:15 AM",
                    category = SmsCategory.PERSONAL,
                    unreadCount = 1,
                    isMms = false,
                ),
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(threads.size),
                    onOpenSettingsClick = {},
                    onOpenThreadClick = { openedThreads += it.threadKey },
                    threads = threads,
                )
            }
        }
        composeRule.waitForIdle()

        // Strip visible and FLAG_SECURE active
        composeRule.onNodeWithTag(RecentOtpsTestTags.STRIP).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("otp:1")).assertIsDisplayed()
        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))

        // Capture screenshot of Inbox with Recent OTPs strip
        val outFile = File("/tmp/inbox_recent_otps_strip.png")
        captureScreenshot(outFile)
        assertTrue(outFile.exists() && outFile.length() > 0L)

        // Tap Copy button (>=48dp touch target)
        composeRule
            .onNodeWithTag(RecentOtpsTestTags.copyButton("otp:1"))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        // Verify sensitive clipboard write, redacted banner, and thread NOT opened
        val clipboard = composeRule.activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip
        assertEquals("482915", clip?.getItemAt(0)?.text?.toString())
        assertTrue(clip?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
        composeRule.onNodeWithTag(InboxTestTags.VAULT_STATUS_BANNER).assertIsDisplayed()
        composeRule.onNodeWithText("Code copied").assertIsDisplayed()
        assertTrue(openedThreads.isEmpty())
    }

    @Test
    fun `InboxHomeScreen does not apply FlagSecure when no recent OTPs exist`() {
        val now = System.currentTimeMillis()
        val threads =
            listOf(
                InboxThreadSummary(
                    threadKey = "personal:1",
                    threadId = 1L,
                    senderAddress = "+919820144110",
                    displayTitle = "Aarav",
                    avatarInitials = "AA",
                    snippet = "No OTP here",
                    timestampEpochMs = now - 60_000L,
                    formattedTimestamp = "10:15 AM",
                    category = SmsCategory.PERSONAL,
                    unreadCount = 0,
                    isMms = false,
                ),
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(threads.size),
                    onOpenSettingsClick = {},
                    threads = threads,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RecentOtpsTestTags.STRIP).assertDoesNotExist()
        assertFalse(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))
    }

    private fun otpThread(
        key: String,
        title: String,
        snippet: String,
        timestampMs: Long,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = key,
            threadId = key.hashCode().toLong(),
            senderAddress = title,
            displayTitle = title,
            avatarInitials = title.take(2).uppercase(),
            snippet = snippet,
            timestampEpochMs = timestampMs,
            formattedTimestamp = "Just now",
            category = SmsCategory.TRANSACTIONS,
            unreadCount = 1,
            isMms = false,
        )

    private fun captureScreenshot(outFile: File) {
        composeRule.runOnUiThread {
            composeRule.activity.actionBar?.hide()
            val decor = composeRule.activity.window.decorView
            val bitmap =
                Bitmap.createBitmap(
                    decor.width.coerceAtLeast(1),
                    decor.height.coerceAtLeast(1),
                    Bitmap.Config.ARGB_8888,
                )
            decor.draw(Canvas(bitmap))
            FileOutputStream(outFile).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
}
