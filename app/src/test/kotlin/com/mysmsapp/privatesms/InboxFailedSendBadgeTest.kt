package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class InboxFailedSendBadgeTest {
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
    fun `failed-send badge renders localized label and TalkBack description and opens thread on tap`() {
        val thread =
            sampleThread(
                threadKey = "thread:failed-1",
                failedMessageCount = 1,
            )
        var openCount = 0

        composeRule.setContent {
            MySmsTheme {
                InboxThreadRow(
                    thread = thread,
                    paletteIndex = 0,
                    isSelected = false,
                    onClick = { openCount += 1 },
                    onLongClick = {},
                )
            }
        }

        val badge = composeRule.onNodeWithTag(InboxTestTags.failedSendBadge(thread.threadKey), useUnmergedTree = true)
        badge.assertIsDisplayed()
        badge.assertContentDescriptionEquals("1 message failed to send. Open conversation to retry.")
        composeRule.onNodeWithText("Not sent", useUnmergedTree = true).assertIsDisplayed()

        val rowNode = composeRule.onNodeWithTag(InboxTestTags.threadRow(thread.threadKey))
        val mergedDescriptions =
            rowNode
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
        assertTrue(mergedDescriptions.any { it.contains("1 message failed to send") })

        rowNode.performClick()
        composeRule.waitForIdle()
        assertEquals(1, openCount)
    }

    @Test
    fun `failed-send badge pluralizes multiple failures and hides when count is zero`() {
        val multiFailed = sampleThread(threadKey = "thread:failed-2", failedMessageCount = 3)
        val cleanThread = sampleThread(threadKey = "thread:clean", failedMessageCount = 0)

        composeRule.setContent {
            MySmsTheme {
                androidx.compose.foundation.layout.Column {
                    InboxThreadRow(
                        thread = multiFailed,
                        paletteIndex = 0,
                        isSelected = false,
                        onClick = {},
                        onLongClick = {},
                    )
                    InboxThreadRow(
                        thread = cleanThread,
                        paletteIndex = 1,
                        isSelected = false,
                        onClick = {},
                        onLongClick = {},
                    )
                }
            }
        }

        val badge = composeRule.onNodeWithTag(InboxTestTags.failedSendBadge(multiFailed.threadKey), useUnmergedTree = true)
        badge.assertIsDisplayed()
        badge.assertContentDescriptionEquals("3 messages failed to send. Open conversation to retry.")
        composeRule.onNodeWithText("3 not sent", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.failedSendBadge(cleanThread.threadKey), useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `failed-send badge coexists cleanly with Draft badge and inbound Retry MMS badge`() {
        val combined =
            sampleThread(
                threadKey = "thread:combined",
                failedMessageCount = 1,
                draftPreview = "Unsent follow-up draft",
                isMms = true,
                mmsDownloadState = MmsDownloadState.RETRYABLE_FAILURE,
            )

        composeRule.setContent {
            MySmsTheme {
                InboxThreadRow(
                    thread = combined,
                    paletteIndex = 0,
                    isSelected = false,
                    onClick = {},
                    onLongClick = {},
                )
            }
        }

        composeRule.onNodeWithTag(InboxTestTags.draftBadge(combined.threadKey), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.draftPreview(combined.threadKey), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.failedSendBadge(combined.threadKey), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.retryMmsBadge(combined.threadKey)).assertIsDisplayed()
    }

    private fun sampleThread(
        threadKey: String,
        failedMessageCount: Int,
        draftPreview: String? = null,
        isMms: Boolean = false,
        mmsDownloadState: MmsDownloadState = if (isMms) MmsDownloadState.DOWNLOADED else MmsDownloadState.NOT_APPLICABLE,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = threadKey,
            threadId = 42L,
            senderAddress = "+919876543210",
            displayTitle = "Priya Sharma",
            avatarInitials = "PS",
            snippet = "Could not deliver message",
            isMms = isMms,
            mmsDownloadState = mmsDownloadState,
            timestampEpochMs = 1_730_000_160_000L,
            formattedTimestamp = "2:15 PM",
            unreadCount = 0,
            category = SmsCategory.PERSONAL,
            draftPreview = draftPreview,
            isLatestMessageOutbound = true,
            failedMessageCount = failedMessageCount,
        )
}
