package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.feature.inbox.UnansweredNudgeEvaluator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1037InboxMuteSnoozeUiAndNudgeTest {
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
    @Suppress("LongMethod")
    fun `distinct mute and snooze badges, TalkBack labels, snooze sheet Unsnooze visibility, and multi-select allMuted`() {
        val nowMs = System.currentTimeMillis()
        val permanentlyMuted =
            sampleThread(threadId = 601L, sender = "+919820144601").copy(
                isMuted = true,
                snoozedUntilEpochMillis = null,
            )
        val activelySnoozed =
            sampleThread(threadId = 602L, sender = "+919820144602").copy(
                isMuted = true,
                snoozedUntilEpochMillis = nowMs + 3_600_000L,
            )
        val normalThread =
            sampleThread(threadId = 603L, sender = "+919820144603").copy(
                isMuted = false,
                snoozedUntilEpochMillis = null,
            )
        val muteCalls = mutableListOf<Pair<List<String>, Boolean>>()
        val clearSnoozeCalls = mutableListOf<List<String>>()

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = false,
                    sortingState = InboxSortingState.UpToDate(3),
                    threads = listOf(permanentlyMuted, activelySnoozed, normalThread),
                    onOpenSettingsClick = {},
                    leftSwipeAction = InboxSwipeAction.MUTE,
                    rightSwipeAction = InboxSwipeAction.SNOOZE,
                    onToggleMuteThreads = { targets, muted -> muteCalls += targets.map { it.threadKey } to muted },
                    onClearSnoozeThreads = { targets -> clearSnoozeCalls += targets.map { it.threadKey } },
                )
            }
        }
        composeRule.waitForIdle()

        // Distinct row badges & TalkBack labels
        composeRule
            .onNodeWithTag(InboxTestTags.muteIndicator("thread:601"), useUnmergedTree = true)
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Muted")
        composeRule
            .onNodeWithTag(InboxTestTags.snoozeIndicator("thread:601"), useUnmergedTree = true)
            .assertDoesNotExist()

        composeRule
            .onNodeWithTag(InboxTestTags.snoozeIndicator("thread:602"), useUnmergedTree = true)
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Snoozed")
        composeRule
            .onNodeWithTag(InboxTestTags.muteIndicator("thread:602"), useUnmergedTree = true)
            .assertDoesNotExist()

        composeRule
            .onNodeWithTag(InboxTestTags.muteIndicator("thread:603"), useUnmergedTree = true)
            .assertDoesNotExist()
        composeRule
            .onNodeWithTag(InboxTestTags.snoozeIndicator("thread:603"), useUnmergedTree = true)
            .assertDoesNotExist()

        // Opening snooze sheet on permanently muted thread must NOT show Unsnooze
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:601")).performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_snooze_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_snooze_clear_btn").assertDoesNotExist()
        composeRule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()

        // Opening snooze sheet on actively snoozed thread MUST show Unsnooze and invoke clearSnooze
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:602")).performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_snooze_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_snooze_clear_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_snooze_clear_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf("thread:602")), clearSnoozeCalls)

        // Swipe mute on permanently muted row unmutes it (muted = false)
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:601")).performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        assertEquals(listOf("thread:601") to false, muteCalls.last())

        // Overflow menu on permanently muted row shows Unmute
        composeRule.onNodeWithTag(InboxTestTags.threadOverflowMenu("thread:601")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Unmute").assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.threadOverflowAction("thread:601", "mute")).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("thread:601") to false, muteCalls.last())

        // Multi-select allMuted: selecting muted + snoozed -> Unmute (muted = false)
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:601")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:602")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MUTE_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("thread:601", "thread:602") to false, muteCalls.last())

        // Multi-select mixed: selecting muted + normal -> Mute (muted = true)
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:601")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:603")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MUTE_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("thread:601", "thread:603") to true, muteCalls.last())
    }

    @Test
    @Suppress("LongMethod")
    fun `unanswered message nudges suppress permanently muted and actively snoozed threads and resume after expiry`() {
        val nowMs = 1_765_500_000_000L
        val overdueTimestampMs = nowMs - 2 * 24 * 60 * 60 * 1000L
        val snoozeUntilMs = nowMs + 60 * 60 * 1000L

        val permanentMuted =
            sampleThread(threadId = 701L, sender = "+919820144701").copy(
                timestampEpochMs = overdueTimestampMs,
                isMuted = true,
                snoozedUntilEpochMillis = null,
                latestMessageId = "sms:701",
                isLatestMessageOutbound = false,
            )
        val timedSnoozed =
            sampleThread(threadId = 702L, sender = "+919820144702").copy(
                timestampEpochMs = overdueTimestampMs,
                isMuted = true,
                snoozedUntilEpochMillis = snoozeUntilMs,
                latestMessageId = "sms:702",
                isLatestMessageOutbound = false,
            )

        // While active: both suppressed
        assertFalse(isThreadCandidateForUnansweredNudge(permanentMuted, nowMs))
        assertFalse(isThreadCandidateForUnansweredNudge(timedSnoozed, nowMs))
        assertNull(
            UnansweredNudgeEvaluator.evaluateForThreadSummary(
                summary = permanentMuted,
                nowMillis = nowMs,
            ),
        )
        assertNull(
            UnansweredNudgeEvaluator.evaluateForThreadSummary(
                summary = timedSnoozed,
                nowMillis = nowMs,
            ),
        )
        assertTrue(
            evaluateInboxUnansweredNudgesFromSummaries(
                threads = listOf(permanentMuted, timedSnoozed),
                nudgesEnabled = true,
                nowMillis = nowMs,
            ).isEmpty(),
        )

        // After snooze window expires: timedSnoozed resumes eligibility, permanentMuted stays suppressed
        val afterExpiryMs = snoozeUntilMs + 1_000L
        assertFalse(isThreadCandidateForUnansweredNudge(permanentMuted, afterExpiryMs))
        assertTrue(isThreadCandidateForUnansweredNudge(timedSnoozed, afterExpiryMs))
        assertNull(
            UnansweredNudgeEvaluator.evaluateForThreadSummary(
                summary = permanentMuted,
                nowMillis = afterExpiryMs,
            ),
        )
        assertNotNull(
            UnansweredNudgeEvaluator.evaluateForThreadSummary(
                summary = timedSnoozed,
                nowMillis = afterExpiryMs,
            ),
        )
        val nudgesAfterExpiry =
            evaluateInboxUnansweredNudgesFromSummaries(
                threads = listOf(permanentMuted, timedSnoozed),
                nudgesEnabled = true,
                nowMillis = afterExpiryMs,
            )
        assertEquals(setOf("thread:702"), nudgesAfterExpiry.keys)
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
            snippet = "Did you get my message?",
            timestampEpochMs = 1_765_500_000_000L,
            formattedTimestamp = "2m",
            unreadCount = 1,
            isMms = false,
            category = SmsCategory.PERSONAL,
        )
}
