package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.OtpCodeExtractor
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class RecentOtpsTimerDecouplingTest {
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
    fun thirtySecondTicksAndExpiryPresetSwitches_doNotRescanThreads() {
        val baseNow = 1_750_000_000_000L
        var clockNow = baseNow
        var expiryMinutes by mutableIntStateOf(5)
        val rawThreads =
            listOf(
                otpThread("otp-active", "HDFC Bank", "Your OTP is 112233.", baseNow - 4L * 60_000L - 40_000L),
                otpThread("otp-12m", "ICICI Bank", "Your OTP is 445566.", baseNow - 12L * 60_000L),
                otpThread("old-thread", "Old Sender", "Hello there", baseNow - 120L * 60_000L),
            )
        val countingThreads = CountingThreadList(rawThreads)

        composeRule.setContent {
            MySmsTheme {
                RecentOtpsSection(
                    threads = countingThreads,
                    expiryMinutes = expiryMinutes,
                    expiredGraceMillis = DEFAULT_EXPIRED_OTP_GRACE_MILLIS,
                    nowEpochMsProvider = { clockNow },
                    onCopyOtp = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals("Expected exactly one initial Stage 1 thread scan", 1, countingThreads.iterationCount.get())
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("otp-active")).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.expiredBadge("otp-active")).assertDoesNotExist()
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("otp-12m")).assertDoesNotExist()

        // Advance clock by 30s so otp-active crosses the 5-minute active window into expired grace.
        clockNow = baseNow + RECENT_OTP_REFRESH_INTERVAL_MS
        composeRule.mainClock.advanceTimeBy(RECENT_OTP_REFRESH_INTERVAL_MS + 100L)
        composeRule.waitForIdle()

        assertEquals("30-second tick must not rescan threads", 1, countingThreads.iterationCount.get())
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("otp-active")).assertIsDisplayed()
        composeRule.onNodeWithTag(RecentOtpsTestTags.expiredBadge("otp-active")).assertIsDisplayed()

        // Switch expiry preset from 5 min -> 15 min: recovers otp-12m without rescanning threads.
        expiryMinutes = 15
        composeRule.waitForIdle()
        assertEquals("Expiry preset switch must reuse cached candidates", 1, countingThreads.iterationCount.get())
        composeRule.onNodeWithTag(RecentOtpsTestTags.card("otp-12m")).assertIsDisplayed()
    }

    @Test
    fun extractRecentOtpCandidates_parsesEachEligibleUnflaggedThreadOnce() {
        val now = 1_750_000_000_000L
        val threads =
            listOf(
                otpThread("t1", "Bank A", "Your OTP is 123456.", now - 60_000L).copy(isOtp = false),
                otpThread("t2", "Friend", "See you at 5pm", now - 120_000L).copy(isOtp = false),
                otpThread("t3", "Archived Bank", "Your OTP is 654321.", now - 30_000L, isArchived = true).copy(isOtp = false),
                otpThread("t4", "Old Bank", "Your OTP is 999888.", now - 60L * 60_000L).copy(isOtp = false),
            )
        val extractCalls = AtomicInteger(0)
        val candidates =
            extractRecentOtpCandidates(
                threads = threads,
                anchorEpochMs = now,
                maxRetentionMillis = 15L * 60_000L,
                otpCodeExtractor = { snippet ->
                    extractCalls.incrementAndGet()
                    OtpCodeExtractor.extractOtpCode(snippet)
                },
            )

        assertEquals("Expected one extraction per non-archived in-window thread", 2, extractCalls.get())
        assertEquals(listOf("t1"), candidates.map { it.threadKey })
    }

    @Test
    fun twoStageProjection_matchesDeriveAcrossPresetsFutureTimestampsAndDeduplication() {
        val now = 1_750_000_000_000L
        val graceMs = DEFAULT_EXPIRED_OTP_GRACE_MILLIS
        val threads =
            listOf(
                // Future duplicate must not shadow the current valid OTP with the same sender/code.
                otpThread("future-dup", "HDFC Bank", "Your OTP is 111222.", now + 60_000L),
                otpThread("current-valid", "hdfc bank", "Your OTP is 111222.", now - 2L * 60_000L),
                otpThread("older-dup", "HDFC BANK", "Your OTP is 111222.", now - 4L * 60_000L),
                otpThread("expired-in-5m", "ICICI Bank", "Your OTP is 333444.", now - 7L * 60_000L),
                otpThread("expired-in-15m", "Axis Bank", "Your OTP is 555666.", now - 18L * 60_000L),
                otpThread("archived-otp", "SBI", "Your OTP is 777888.", now - 60_000L, isArchived = true),
            )
        val candidates =
            extractRecentOtpCandidates(
                threads = threads,
                anchorEpochMs = now,
                maxRetentionMillis = MAX_SUPPORTED_OTP_EXPIRY_WINDOW_MILLIS + graceMs,
            )

        for (presetMinutes in SUPPORTED_OTP_EXPIRY_MINUTES) {
            val windowMs = presetMinutes.toLong() * 60_000L
            val expected = deriveRecentOtpItems(threads, now, windowMs, graceMs)
            val actual = projectRecentOtpItems(candidates, now, windowMs, graceMs)
            assertEquals("Mismatch for preset ${presetMinutes}m", expected, actual)
        }

        val fiveMinItems = projectRecentOtpItems(candidates, now, 5L * 60_000L, graceMs)
        assertEquals(listOf("current-valid", "expired-in-5m"), fiveMinItems.map { it.threadKey })
        assertFalse(fiveMinItems[0].isExpired)
        assertTrue(fiveMinItems[1].isExpired)
    }

    @Test
    fun benchmark_stage2TickProjectionVsFull2000ThreadScan() {
        val now = 1_750_000_000_000L
        val graceMs = DEFAULT_EXPIRED_OTP_GRACE_MILLIS
        val threads =
            List(2_000) { index ->
                if (index < 5) {
                    otpThread(
                        "otp-$index",
                        "Bank $index",
                        "Your verification code is ${100000 + index}.",
                        now - index * 60_000L,
                    ).copy(isOtp = false)
                } else {
                    otpThread(
                        "msg-$index",
                        "Sender $index",
                        "Regular conversation message $index",
                        now - index * 60_000L,
                    ).copy(isOtp = false)
                }
            }
        val candidates =
            extractRecentOtpCandidates(
                threads = threads,
                anchorEpochMs = now,
                maxRetentionMillis = MAX_SUPPORTED_OTP_EXPIRY_WINDOW_MILLIS + graceMs,
            )

        val fullScanStart = System.nanoTime()
        repeat(20) {
            deriveRecentOtpItems(threads, now + 30_000L, RECENT_OTP_WINDOW_MILLIS, graceMs)
        }
        val fullScanNs = System.nanoTime() - fullScanStart

        val stage2Start = System.nanoTime()
        repeat(20) {
            projectRecentOtpItems(candidates, now + 30_000L, RECENT_OTP_WINDOW_MILLIS, graceMs)
        }
        val stage2Ns = System.nanoTime() - stage2Start

        assertTrue(
            "Expected Stage 2 projection (${stage2Ns}ns) to be faster than full 2000-thread scan (${fullScanNs}ns)",
            stage2Ns < fullScanNs,
        )
    }

    private fun otpThread(
        key: String,
        title: String,
        snippet: String,
        timestampEpochMs: Long,
        isArchived: Boolean = false,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = key,
            threadId = key.hashCode().toLong(),
            senderAddress = "AD-BANK",
            displayTitle = title,
            avatarInitials = "BK",
            snippet = snippet,
            timestampEpochMs = timestampEpochMs,
            formattedTimestamp = "Now",
            unreadCount = 1,
            isMms = false,
            category = SmsCategory.TRANSACTIONS,
            isOtp = true,
            isArchived = isArchived,
        )
}

private class CountingThreadList(
    private val delegate: List<InboxThreadSummary>,
) : AbstractList<InboxThreadSummary>() {
    val iterationCount = AtomicInteger(0)

    override val size: Int get() = delegate.size

    override fun get(index: Int): InboxThreadSummary = delegate[index]

    override fun iterator(): MutableIterator<InboxThreadSummary> {
        iterationCount.incrementAndGet()
        return delegate.toMutableList().iterator()
    }
}
