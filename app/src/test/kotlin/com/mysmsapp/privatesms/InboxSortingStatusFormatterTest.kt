package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.InboxSortingState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class InboxSortingStatusFormatterTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `localizedInboxSortingStatusText throttles rapid SortingInBackground counts into coarse batches`() {
        val rendered = mutableMapOf<String, String>()
        composeRule.setContent {
            rendered["p1"] =
                localizedInboxSortingStatusText(
                    InboxSortingState.SortingInBackground(processedMessages = 1, totalMessages = 200),
                )
            rendered["p49"] =
                localizedInboxSortingStatusText(
                    InboxSortingState.SortingInBackground(processedMessages = 49, totalMessages = 200),
                )
            rendered["p50"] =
                localizedInboxSortingStatusText(
                    InboxSortingState.SortingInBackground(processedMessages = 50, totalMessages = 200),
                )
            rendered["p99"] =
                localizedInboxSortingStatusText(
                    InboxSortingState.SortingInBackground(processedMessages = 99, totalMessages = 200),
                )
            rendered["p200"] =
                localizedInboxSortingStatusText(
                    InboxSortingState.SortingInBackground(processedMessages = 200, totalMessages = 200),
                )
            rendered["blocked"] = localizedInboxSortingStatusText(InboxSortingState.BlockedUntilOnboardingComplete)
            rendered["paused"] = localizedInboxSortingStatusText(InboxSortingState.PausedDefaultSmsRoleLost)
        }
        composeRule.waitForIdle()

        assertEquals("Sorting inbox on-device", rendered["p1"])
        assertEquals("Sorting inbox on-device", rendered["p49"])
        assertEquals("Sorting inbox on-device · 50+ SMS & MMS scanned", rendered["p50"])
        assertEquals("Sorting inbox on-device · 50+ SMS & MMS scanned", rendered["p99"])
        assertEquals("Sorting inbox on-device · 200 SMS & MMS scanned", rendered["p200"])
        assertEquals(
            "Setup pending · Inbox sorting waits until default SMS setup completes.",
            rendered["blocked"],
        )
        assertEquals(
            "Background inbox sorting paused · Restore default SMS access in Settings.",
            rendered["paused"],
        )
    }
}
