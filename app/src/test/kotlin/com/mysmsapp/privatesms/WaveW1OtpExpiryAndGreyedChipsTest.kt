package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.PRIVATE_SMS_FILTER_CHIP_CHECK_TAG
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.Dispatchers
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
class WaveW1OtpExpiryAndGreyedChipsTest {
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
    fun `SharedPreferencesOtpExpiryPreferencesStore persists normalized expiry across instances`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context
            .getSharedPreferences(SharedPreferencesOtpExpiryPreferencesStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        val firstStore = SharedPreferencesOtpExpiryPreferencesStore(context, Dispatchers.Unconfined)
        assertEquals(DEFAULT_OTP_EXPIRY_MINUTES, firstStore.currentExpiryMinutes())

        firstStore.setExpiryMinutes(15)
        assertEquals(15, firstStore.currentExpiryMinutes())

        val reloadedStore = SharedPreferencesOtpExpiryPreferencesStore(context, Dispatchers.Unconfined)
        assertEquals(15, reloadedStore.currentExpiryMinutes())

        // Unsupported values snap to nearest supported preset
        reloadedStore.setExpiryMinutes(2)
        assertEquals(5, reloadedStore.currentExpiryMinutes())
    }

    @Test
    fun `deriveRecentOtpItems separates active, muted expired in grace window, and fully removed OTPs`() {
        val now = 1_750_000_000_000L
        val fiveMinMs = 5L * 60_000L
        val graceMs = 5L * 60_000L
        val threads =
            listOf(
                otpThread("active", "HDFC Bank", "Your OTP is 112233.", now - 2L * 60_000L),
                otpThread("expired", "ICICI Bank", "Your OTP is 445566.", now - 7L * 60_000L),
                otpThread("removed", "Axis Bank", "Your OTP is 778899.", now - 12L * 60_000L),
            )

        val derived =
            deriveRecentOtpItems(
                threads = threads,
                nowEpochMs = now,
                windowMillis = fiveMinMs,
                expiredGraceMillis = graceMs,
            )

        assertEquals(2, derived.size)
        assertEquals("active", derived[0].threadKey)
        assertFalse(derived[0].isExpired)
        assertEquals("expired", derived[1].threadKey)
        assertTrue(derived[1].isExpired)
    }

    @Test
    fun `RecentOtpsStrip renders greyed expired chip and updates expiry window via selector`() {
        val now = 1_750_000_000_000L
        val prefsStore = InMemoryOtpExpiryPreferencesStore(initialExpiryMinutes = 5)
        val copiedCodes = mutableListOf<String>()
        val threads =
            listOf(
                otpThread("otp_active", "HDFC Bank", "Your HDFC OTP is 482915.", now - 2L * 60_000L),
                otpThread("otp_expired", "Google", "G-604219 is your verification code.", now - 7L * 60_000L),
            )

        composeRule.setContent {
            val expiryMinutes by prefsStore.expiryMinutes.collectAsStateWithLifecycle()
            MySmsTheme(darkTheme = false) {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(threads.size),
                    onOpenSettingsClick = {},
                    threads = threads,
                    onCopyRecentOtp = { copiedCodes += it.code },
                    otpExpiryMinutes = expiryMinutes,
                    onOtpExpiryMinutesChange = { prefsStore.setExpiryMinutes(it) },
                    nowEpochMsProvider = { now },
                )
            }
        }
        composeRule.waitForIdle()

        // Active OTP is enabled; scroll to 7-minute-old OTP which is expired under 5-minute window
        composeRule.onNodeWithText("Last 5 min").assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.copyButton("otp_active")).assertIsEnabled()
        composeRule
            .onNodeWithTag(RecentOtpsTestTags.CARDS_ROW)
            .performScrollToNode(hasTestTag(RecentOtpsTestTags.card("otp_expired")))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RecentOtpsTestTags.expiredBadge("otp_expired")).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.copyButton("otp_expired")).assertIsNotEnabled()

        val screenshotFile = File("/tmp/recent_otps_active_and_expired.png")
        captureScreenshot(screenshotFile)
        assertTrue(screenshotFile.exists() && screenshotFile.length() > 0L)

        // Tap expiry selector pill (>=48dp) and switch to 10 min -> 7-min-old OTP becomes active again
        composeRule
            .onNodeWithTag(RecentOtpsTestTags.EXPIRY_SELECTOR)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RecentOtpsTestTags.expiryOption(10))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(10, prefsStore.currentExpiryMinutes())
        composeRule.onNodeWithText("Last 10 min").assertIsDisplayed()
        composeRule
            .onNodeWithTag(RecentOtpsTestTags.CARDS_ROW)
            .performScrollToNode(hasTestTag(RecentOtpsTestTags.card("otp_expired")))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RecentOtpsTestTags.expiredBadge("otp_expired")).assertDoesNotExist()
        composeRule.onNodeWithTag(RecentOtpsTestTags.copyButton("otp_expired")).assertIsEnabled()
    }

    @Test
    fun `OtpExpiryOptionsRow exposes SelectableGroup, RadioButton role, checkmark, contentDescription, and 48dp targets`() {
        val now = 1_750_000_000_000L
        val prefsStore = InMemoryOtpExpiryPreferencesStore(initialExpiryMinutes = 5)
        var themePref by mutableStateOf(ThemePreference.LIGHT)
        val threads =
            listOf(
                otpThread("otp_active", "HDFC Bank", "Your HDFC OTP is 482915.", now - 2L * 60_000L),
            )

        composeRule.setContent {
            val expiryMinutes by prefsStore.expiryMinutes.collectAsStateWithLifecycle()
            MySmsTheme(themePreference = themePref) {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(threads.size),
                    onOpenSettingsClick = {},
                    threads = threads,
                    onCopyRecentOtp = {},
                    otpExpiryMinutes = expiryMinutes,
                    onOtpExpiryMinutesChange = { prefsStore.setExpiryMinutes(it) },
                    nowEpochMsProvider = { now },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RecentOtpsTestTags.EXPIRY_SELECTOR).performClick()
        composeRule.waitForIdle()

        val groupMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
        val radioMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)

        listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED).forEach { theme ->
            themePref = theme
            composeRule.waitForIdle()

            composeRule
                .onNodeWithTag(RecentOtpsTestTags.EXPIRY_OPTIONS_ROW)
                .assertIsDisplayed()
                .assert(groupMatcher)

            composeRule
                .onNode(hasTestTag(RecentOtpsTestTags.expiryOption(5)) and hasAnyAncestor(groupMatcher))
                .assert(radioMatcher)
                .assertIsSelected()
                .assertHeightIsAtLeast(48.dp)
                .assertContentDescriptionEquals("5 min, show OTPs as active")

            composeRule
                .onNode(hasTestTag(RecentOtpsTestTags.expiryOption(10)) and hasAnyAncestor(groupMatcher))
                .assert(radioMatcher)
                .assertIsNotSelected()
                .assertHeightIsAtLeast(48.dp)
                .assertContentDescriptionEquals("10 min, show OTPs as active")

            composeRule
                .onAllNodesWithTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG, useUnmergedTree = true)
                .assertCountEquals(1)
        }

        // Selecting 10 min updates selection and moves decorative checkmark
        composeRule.onNodeWithTag(RecentOtpsTestTags.expiryOption(10)).performClick()
        composeRule.waitForIdle()
        assertEquals(10, prefsStore.currentExpiryMinutes())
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
            isOtp = true,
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
