package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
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
class InboxRecentOtpsFilterTest {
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
    fun `Dual-SIM filter scopes RecentOtpsSection to selected SIM and restores on All SIMs`() {
        val nowMs = 1_750_000_000_000L
        val threads =
            listOf(
                sampleOtpThread("thread:otp_sim1", "HDFC Bank", "482910", nowMs - 60_000L, 1)
                    .copy(threadId = 101L, simBadgeLabel = "SIM 1"),
                sampleOtpThread("thread:otp_sim2", "ICICI Bank", "739204", nowMs - 120_000L, 0)
                    .copy(threadId = 102L, simBadgeLabel = "SIM 2"),
                sampleOtpThread("thread:otp_archived", "SBI", "551199", nowMs - 180_000L, 1)
                    .copy(threadId = 103L, isArchived = true, simBadgeLabel = "SIM 1"),
            )

        setInboxContent(threads = threads, availableSims = dualSims(), nowMs = nowMs)

        composeRule.onNodeWithTag(RecentOtpsTestTags.STRIP).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_sim1")).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_sim2")).assertExists()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_archived")).assertDoesNotExist()

        composeRule.onNodeWithTag(InboxTestTags.simFilterChip(1)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_sim1")).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_sim2")).assertDoesNotExist()

        composeRule.onNodeWithTag(InboxTestTags.simFilterChip(2)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_sim2")).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_sim1")).assertDoesNotExist()

        composeRule.onNodeWithTag(InboxTestTags.filterChip(InboxFilterTab.TRANSACTIONS)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_sim2")).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_sim1")).assertDoesNotExist()

        composeRule.onNodeWithTag(InboxTestTags.SIM_FILTER_ALL).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_sim1")).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_sim2")).assertExists()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_archived")).assertDoesNotExist()

        composeRule.onNodeWithTag(InboxTestTags.filterChip(InboxFilterTab.ALL_MESSAGES)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_sim1")).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_sim2")).assertExists()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_archived")).assertDoesNotExist()
    }

    @Test
    fun `Dual-SIM filter hides RecentOtpsSection above empty state when selected SIM has no threads`() {
        val nowMs = 1_750_000_000_000L
        val threads =
            listOf(
                sampleOtpThread("thread:otp_sim1_only", "HDFC Bank", "482910", nowMs - 60_000L, 1)
                    .copy(threadId = 151L, simBadgeLabel = "SIM 1"),
            )

        setInboxContent(threads = threads, availableSims = dualSims(), nowMs = nowMs)

        composeRule.onNodeWithTag(RecentOtpsTestTags.STRIP).assertIsDisplayed()

        composeRule.onNodeWithTag(InboxTestTags.simFilterChip(2)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RecentOtpsTestTags.STRIP).assertDoesNotExist()
        composeRule.onNodeWithTag(InboxTestTags.EMPTY_STATE).assertIsDisplayed()

        composeRule.onNodeWithTag(InboxTestTags.SIM_FILTER_ALL).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RecentOtpsTestTags.STRIP).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_sim1_only")).assertIsDisplayed()
    }

    @Test
    fun `Unread filter hides read OTPs and marking unread OTP read removes it from strip`() {
        val nowMs = 1_750_000_000_000L
        var threadsState by mutableStateOf(
            listOf(
                sampleOtpThread("thread:otp_unread", "HDFC Bank", "482910", nowMs - 60_000L, 1).copy(threadId = 201L),
                sampleOtpThread("thread:otp_read", "Axis Bank", "619420", nowMs - 120_000L, 0).copy(threadId = 202L),
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMS",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(threadsState.size),
                    onOpenSettingsClick = {},
                    threads = threadsState,
                    onToggleReadThreads = { targets, markRead ->
                        val targetKeys = targets.mapTo(mutableSetOf()) { it.threadKey }
                        threadsState =
                            threadsState.map { thread ->
                                if (thread.threadKey in targetKeys) {
                                    thread.copy(unreadCount = if (markRead) 0 else 1)
                                } else {
                                    thread
                                }
                            }
                    },
                    nowEpochMsProvider = { nowMs },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RecentOtpsTestTags.STRIP).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_unread")).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_read")).assertDoesNotExist()

        composeRule.onNodeWithTag(RecentOtpsTestTags.markReadButton("thread:otp_unread")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_unread")).assertDoesNotExist()
        composeRule.onNodeWithTag(RecentOtpsTestTags.STRIP).assertDoesNotExist()
        composeRule.onNodeWithTag(InboxTestTags.EMPTY_STATE).assertIsDisplayed()

        composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RecentOtpsTestTags.STRIP).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_unread")).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_read")).assertExists()
    }

    @Test
    fun `Drafts filter hides OTPs without drafts and hides strip above empty state when none match`() {
        val nowMs = 1_750_000_000_000L
        var threadsState by mutableStateOf(
            listOf(
                sampleOtpThread("thread:otp_with_draft", "HDFC Bank", "482910", nowMs - 60_000L, 1)
                    .copy(threadId = 301L, draftPreview = "Need support", hasDraft = true),
                sampleOtpThread("thread:otp_no_draft", "Kotak Bank", "804122", nowMs - 120_000L, 1)
                    .copy(threadId = 302L),
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMS",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(threadsState.size),
                    onOpenSettingsClick = {},
                    threads = threadsState,
                    nowEpochMsProvider = { nowMs },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.DRAFTS_FILTER_CHIP).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RecentOtpsTestTags.STRIP).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_with_draft")).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_no_draft")).assertDoesNotExist()

        composeRule.runOnIdle {
            threadsState = threadsState.map { it.copy(draftPreview = null, hasDraft = false) }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RecentOtpsTestTags.STRIP).assertDoesNotExist()
        composeRule.onNodeWithTag(InboxTestTags.EMPTY_STATE).assertIsDisplayed()

        composeRule.onNodeWithTag(InboxTestTags.DRAFTS_FILTER_CHIP).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RecentOtpsTestTags.STRIP).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_with_draft")).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_no_draft")).assertExists()

        composeRule.onNodeWithTag(InboxTestTags.filterChip(InboxFilterTab.TRANSACTIONS)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RecentOtpsTestTags.STRIP).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_with_draft")).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("thread:otp_no_draft")).assertExists()
    }

    private fun setInboxContent(
        threads: List<InboxThreadSummary>,
        availableSims: List<ActiveSimSlot>,
        nowMs: Long,
    ) {
        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMS",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(threads.size),
                    onOpenSettingsClick = {},
                    threads = threads,
                    availableSims = availableSims,
                    nowEpochMsProvider = { nowMs },
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun dualSims(): List<ActiveSimSlot> =
        listOf(
            ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Jio", displayName = "SIM 1"),
            ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, carrierName = "Airtel", displayName = "SIM 2"),
        )

    private fun sampleOtpThread(
        key: String,
        senderTitle: String,
        code: String,
        timestampEpochMs: Long,
        unreadCount: Int,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = key,
            threadId = 1L,
            senderAddress = "AX-${senderTitle.take(6).uppercase()}-S",
            displayTitle = senderTitle,
            avatarInitials = senderTitle.take(2).uppercase(),
            snippet = "Your OTP is $code for login.",
            timestampEpochMs = timestampEpochMs,
            formattedTimestamp = "1m",
            category = SmsCategory.TRANSACTIONS,
            unreadCount = unreadCount,
            isMms = false,
            isOtp = true,
        )
}
