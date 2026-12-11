package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class InboxRetryMmsBadgeTest {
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
    val composeRule = createComposeRule()

    @Test
    fun `Retry MMS badge has at least 48dp touch target, triggers retry callback, and transitions to Downloading`() {
        val thread =
            InboxThreadSummary(
                threadKey = "thread:42",
                threadId = 42L,
                senderAddress = "+919876543210",
                displayTitle = "Priya Sharma",
                avatarInitials = "PS",
                snippet = "MMS download failed · Tap Retry MMS",
                timestampEpochMs = 1_730_000_160_000L,
                formattedTimestamp = "2:15 PM",
                category = SmsCategory.PERSONAL,
                unreadCount = 1,
                isMms = true,
                mmsDownloadState = MmsDownloadState.RETRYABLE_FAILURE,
            )

        var retryClickCount = 0
        var retrying by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                InboxThreadRow(
                    thread = thread,
                    paletteIndex = 0,
                    isSelected = false,
                    isRetryingMms = retrying,
                    onClick = {},
                    onLongClick = {},
                    onRetryMmsClick = {
                        retryClickCount += 1
                        retrying = true
                    },
                )
            }
        }

        val badgeNode = composeRule.onNodeWithTag(InboxTestTags.retryMmsBadge("thread:42"))
        badgeNode
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Retry MMS").assertIsDisplayed()

        badgeNode.performClick()
        composeRule.waitForIdle()

        assertEquals(1, retryClickCount)
        composeRule.onNodeWithText("Downloading…").assertIsDisplayed()
        badgeNode.assertIsNotEnabled()
    }
}
