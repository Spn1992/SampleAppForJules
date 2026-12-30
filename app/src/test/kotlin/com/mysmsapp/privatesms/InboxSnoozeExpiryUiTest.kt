package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class InboxSnoozeExpiryUiTest {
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
    fun `inbox row snooze indicator auto-dismisses at expiration while permanent mute stays visible`() {
        val baseNowMs = 1_766_000_000_000L
        val snoozeDurationMs = 4_000L
        val snoozedThread =
            sampleThread(threadId = 901L, sender = "+919820144901").copy(
                isMuted = true,
                snoozedUntilEpochMillis = baseNowMs + snoozeDurationMs,
            )
        val permanentlyMutedThread =
            sampleThread(threadId = 902L, sender = "+919820144902").copy(
                isMuted = true,
                snoozedUntilEpochMillis = null,
            )

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = false,
                    sortingState = InboxSortingState.UpToDate(2),
                    threads = listOf(snoozedThread, permanentlyMutedThread),
                    onOpenSettingsClick = {},
                    nowEpochMsProvider = { baseNowMs },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(InboxTestTags.snoozeIndicator("thread:901"), useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(InboxTestTags.muteIndicator("thread:902"), useUnmergedTree = true)
            .assertIsDisplayed()

        composeRule.mainClock.advanceTimeBy(snoozeDurationMs + 100L)
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(InboxTestTags.snoozeIndicator("thread:901"), useUnmergedTree = true)
            .assertDoesNotExist()
        composeRule
            .onNodeWithTag(InboxTestTags.muteIndicator("thread:901"), useUnmergedTree = true)
            .assertDoesNotExist()
        composeRule
            .onNodeWithTag(InboxTestTags.muteIndicator("thread:902"), useUnmergedTree = true)
            .assertIsDisplayed()
    }

    private fun sampleThread(
        threadId: Long,
        sender: String,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = "thread:$threadId",
            threadId = threadId,
            senderAddress = sender,
            displayTitle = "Contact $threadId",
            avatarInitials = "C",
            snippet = "See you soon",
            timestampEpochMs = 1_766_000_000_000L,
            formattedTimestamp = "10:00 AM",
            unreadCount = 0,
            isMms = false,
            category = SmsCategory.PERSONAL,
        )
}
