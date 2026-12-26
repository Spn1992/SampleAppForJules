package com.mysmsapp.privatesms.feature.blocking

import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.Trai1909ReportStatus
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BlockingFilterAndSpamStatsMemoizationTest {
    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        unmockkStatic("com.mysmsapp.privatesms.feature.blocking.Trai1909ReportModelsKt")
        unmockkStatic("com.mysmsapp.privatesms.feature.blocking.SpamProtectionStatsKt")
    }

    @Test
    fun `BlockingUiState filteredReport1909History caches per instance and preserves data class semantics`() {
        val filterCalls = AtomicInteger(0)
        mockkStatic("com.mysmsapp.privatesms.feature.blocking.Trai1909ReportModelsKt")
        every { filterTrai1909Reports(any(), any()) } answers {
            filterCalls.incrementAndGet()
            callOriginal()
        }

        val reports = sampleReports(count = 20)
        val stateA =
            BlockingUiState(
                report1909HistoryState = Report1909HistoryContentState.Populated(reports),
                report1909HistoryFilterQuery = "SPAMCO-003",
            )
        val stateB =
            BlockingUiState(
                report1909HistoryState = Report1909HistoryContentState.Populated(reports),
                report1909HistoryFilterQuery = "SPAMCO-003",
            )

        assertEquals(0, filterCalls.get())
        val firstRead = stateA.filteredReport1909History
        val secondRead = stateA.filteredReport1909History
        assertEquals(1, firstRead.size)
        assertSame(firstRead, secondRead)
        assertEquals(1, filterCalls.get())

        // Data class equality and hashCode ignore body lazy delegates.
        assertEquals(stateA, stateB)
        assertEquals(stateA.hashCode(), stateB.hashCode())

        val updated = stateA.copy(report1909HistoryFilterQuery = "SPAMCO-005")
        assertEquals(1, updated.filteredReport1909History.size)
        assertEquals("rep-005", updated.filteredReport1909History.single().reportId)
        assertEquals(2, filterCalls.get())
    }

    @Test
    fun `BlockingUiState effectiveSpamStats caches per instance and bypasses compute when spamStats is present`() {
        val statsCalls = AtomicInteger(0)
        mockkStatic("com.mysmsapp.privatesms.feature.blocking.SpamProtectionStatsKt")
        every { computeSpamProtectionStats(any(), any()) } answers {
            statsCalls.incrementAndGet()
            callOriginal()
        }

        val rules = sampleRules(count = 10)
        val quarantined = sampleQuarantinedMessages(ruleCount = 10, messagesPerRule = 2)
        val fallbackState =
            BlockingUiState(
                contentState = BlockingContentState.Populated(rules),
                quarantinedState = QuarantinedContentState.Populated(quarantined),
                spamStats = null,
            )
        val equalFallbackState = fallbackState.copy()

        assertEquals(0, statsCalls.get())
        val firstStats = fallbackState.effectiveSpamStats
        val secondStats = fallbackState.effectiveSpamStats
        assertSame(firstStats, secondStats)
        assertEquals(1, statsCalls.get())
        assertEquals(20, firstStats.ruleBlockedCount)
        assertEquals(10, firstStats.activeRulesCount)
        assertEquals(2, firstStats.ruleHitCounts["rule-000"])
        assertEquals(fallbackState, equalFallbackState)
        assertEquals(fallbackState.hashCode(), equalFallbackState.hashCode())

        val explicitStats =
            SpamProtectionStats(
                totalQuarantinedCount = 99,
                ruleBlockedCount = 42,
                spamDetectedCount = 57,
                activeRulesCount = 10,
                ruleHitCounts = mapOf("rule-000" to 7),
            )
        val precomputedState = fallbackState.copy(spamStats = explicitStats)
        assertSame(explicitStats, precomputedState.effectiveSpamStats)
        assertEquals(1, statsCalls.get())
    }

    @Test
    fun `BlockingScreen skips 1909 report filtering when overlay is closed and filters once when opened`() {
        val filterCalls = AtomicInteger(0)
        mockkStatic("com.mysmsapp.privatesms.feature.blocking.Trai1909ReportModelsKt")
        every { filterTrai1909Reports(any(), any()) } answers {
            filterCalls.incrementAndGet()
            callOriginal()
        }

        val reports = sampleReports(count = 25)
        var uiState by mutableStateOf(
            BlockingUiState(
                contentState = BlockingContentState.Empty,
                activeOverlay = BlockingOverlayState.None,
                report1909HistoryState = Report1909HistoryContentState.Populated(reports),
                report1909HistoryFilterQuery = "SPAMCO-004",
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(state = uiState)
            }
        }
        composeRule.waitForIdle()
        assertEquals(
            "Closed 1909 history overlay must not run report filtering on initial composition",
            0,
            filterCalls.get(),
        )

        // Trigger unrelated recompositions while overlay stays closed and query stays non-blank.
        uiState = uiState.copy(statusBannerMessage = "Rule saved")
        composeRule.waitForIdle()
        uiState = uiState.copy(trustedSenderInput = "HDFCBK")
        composeRule.waitForIdle()
        assertEquals(
            "Unrelated recompositions with closed 1909 overlay must still skip report filtering",
            0,
            filterCalls.get(),
        )

        // Opening the overlay should immediately compute and display the filtered list once.
        uiState = uiState.copy(activeOverlay = BlockingOverlayState.Report1909History())
        composeRule.waitForIdle()
        assertEquals(1, filterCalls.get())
        composeRule.onNodeWithTag("report_1909_history_row_rep-004").assertIsDisplayed()
        composeRule.onNodeWithTag("report_1909_history_row_rep-000").assertDoesNotExist()

        // Unrelated recomposition while overlay is open must reuse remembered filtered reports.
        uiState = uiState.copy(statusBannerMessage = "Banner updated")
        composeRule.waitForIdle()
        assertEquals(1, filterCalls.get())

        // Closing the overlay while keeping non-blank query must skip filtering on later recompositions.
        uiState = uiState.copy(activeOverlay = BlockingOverlayState.None)
        composeRule.waitForIdle()
        uiState = uiState.copy(statusBannerMessage = "After close")
        composeRule.waitForIdle()
        assertEquals(1, filterCalls.get())

        // Reopening the overlay must immediately show the filtered list again.
        uiState = uiState.copy(activeOverlay = BlockingOverlayState.Report1909History())
        composeRule.waitForIdle()
        assertEquals(2, filterCalls.get())
        composeRule.onNodeWithTag("report_1909_history_row_rep-004").assertIsDisplayed()
    }

    @Test
    fun `BlockingScreen computes fallback spam stats once across header and visible rule rows and updates on input changes`() {
        val statsCalls = AtomicInteger(0)
        mockkStatic("com.mysmsapp.privatesms.feature.blocking.SpamProtectionStatsKt")
        every { computeSpamProtectionStats(any(), any()) } answers {
            statsCalls.incrementAndGet()
            callOriginal()
        }

        val initialRules = sampleRules(count = 6)
        val initialQuarantined = sampleQuarantinedMessages(ruleCount = 6, messagesPerRule = 2)
        var uiState by mutableStateOf(
            BlockingUiState(
                contentState = BlockingContentState.Populated(initialRules),
                quarantinedState = QuarantinedContentState.Populated(initialQuarantined),
                spamStats = null,
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(state = uiState)
            }
        }
        composeRule.waitForIdle()

        assertEquals(
            "Fallback spam stats must be computed once across header and all visible rule rows",
            1,
            statsCalls.get(),
        )
        composeRule.onNodeWithTag("blocking_stat_rule_blocked").assertTextContains("12")
        composeRule.onNodeWithTag("blocking_stat_active_rules").assertTextContains("6")

        // Unrelated UI state changes must not recompute fallback spam stats.
        uiState = uiState.copy(statusBannerMessage = "Updated banner")
        composeRule.waitForIdle()
        uiState = uiState.copy(trustedSenderInput = "ICICIB")
        composeRule.waitForIdle()
        assertEquals(1, statsCalls.get())

        // Updating quarantinedState must recompute once and refresh displayed counts.
        val expandedQuarantined = sampleQuarantinedMessages(ruleCount = 6, messagesPerRule = 3)
        uiState = uiState.copy(quarantinedState = QuarantinedContentState.Populated(expandedQuarantined))
        composeRule.waitForIdle()
        assertEquals(2, statsCalls.get())
        composeRule.onNodeWithTag("blocking_stat_rule_blocked").assertTextContains("18")

        // Updating contentState must recompute once and refresh active rule count.
        val fewerRules = initialRules.take(4)
        uiState = uiState.copy(contentState = BlockingContentState.Populated(fewerRules))
        composeRule.waitForIdle()
        assertEquals(3, statsCalls.get())
        composeRule.onNodeWithTag("blocking_stat_active_rules").assertTextContains("4")

        // Providing precomputed spamStats must update UI without invoking computeSpamProtectionStats.
        uiState =
            uiState.copy(
                spamStats =
                    SpamProtectionStats(
                        totalQuarantinedCount = 50,
                        ruleBlockedCount = 31,
                        spamDetectedCount = 19,
                        activeRulesCount = 4,
                        ruleHitCounts = mapOf("rule-000" to 11),
                    ),
            )
        composeRule.waitForIdle()
        assertEquals(3, statsCalls.get())
        composeRule.onNodeWithTag("blocking_stat_rule_blocked").assertTextContains("31")
    }

    @Test
    fun `fixed dataset measurement verifies bounded filter and stats work across recompositions`() {
        val filterCalls = AtomicInteger(0)
        val statsCalls = AtomicInteger(0)
        mockkStatic("com.mysmsapp.privatesms.feature.blocking.Trai1909ReportModelsKt")
        mockkStatic("com.mysmsapp.privatesms.feature.blocking.SpamProtectionStatsKt")
        every { filterTrai1909Reports(any(), any()) } answers {
            filterCalls.incrementAndGet()
            callOriginal()
        }
        every { computeSpamProtectionStats(any(), any()) } answers {
            statsCalls.incrementAndGet()
            callOriginal()
        }

        val rules = sampleRules(count = 100)
        val quarantined = sampleQuarantinedMessages(ruleCount = 100, messagesPerRule = 5)
        val reports = sampleReports(count = 300)

        var uiState by mutableStateOf(
            BlockingUiState(
                contentState = BlockingContentState.Populated(rules),
                quarantinedState = QuarantinedContentState.Populated(quarantined),
                spamStats = null,
                activeOverlay = BlockingOverlayState.None,
                report1909HistoryState = Report1909HistoryContentState.Populated(reports),
                report1909HistoryFilterQuery = "SPAMCO-042",
            ),
        )

        val startNanos = System.nanoTime()
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(state = uiState)
            }
        }
        composeRule.waitForIdle()

        repeat(10) { step ->
            uiState = uiState.copy(statusBannerMessage = "Step $step")
            composeRule.waitForIdle()
        }
        val elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000.0
        println(
            "BLOCKING_MEMOIZATION_BENCHMARK: filterCalls=${filterCalls.get()}, " +
                "statsCalls=${statsCalls.get()}, elapsedMs=$elapsedMillis",
        )

        assertEquals(0, filterCalls.get())
        assertEquals(1, statsCalls.get())
    }

    private fun sampleRules(count: Int): List<BlockRuleItem> =
        List(count) { index ->
            val suffix = index.toString().padStart(3, '0')
            BlockRuleItem(
                ruleId = "rule-$suffix",
                type = BlockRuleType.SENDER,
                kind = BlockingRuleKind.SENDER,
                pattern = "SPAM-$suffix",
                isEnabled = true,
                createdAtEpochMillis = 1_796_400_000_000L + index,
            )
        }

    private fun sampleQuarantinedMessages(
        ruleCount: Int,
        messagesPerRule: Int,
    ): List<QuarantinedMessageItem> =
        buildList(ruleCount * messagesPerRule) {
            for (ruleIndex in 0 until ruleCount) {
                val suffix = ruleIndex.toString().padStart(3, '0')
                for (msgIndex in 0 until messagesPerRule) {
                    add(
                        QuarantinedMessageItem(
                            smsId = "sms-$suffix-$msgIndex",
                            senderAddress = "VM-SPAM-$suffix",
                            body = "Promotional alert $suffix #$msgIndex",
                            timestampEpochMillis = 1_796_400_000_000L + ruleIndex * 100L + msgIndex,
                            reason =
                                QuarantineReason.BlockedRule(
                                    ruleId = "rule-$suffix",
                                    ruleType = BlockRuleType.SENDER,
                                    pattern = "SPAM-$suffix",
                                    ruleKind = BlockingRuleKind.SENDER,
                                ),
                            simSlot = 0,
                        ),
                    )
                }
            }
        }

    private fun sampleReports(count: Int): List<Trai1909ReportItem> =
        List(count) { index ->
            val suffix = index.toString().padStart(3, '0')
            Trai1909ReportItem(
                reportId = "rep-$suffix",
                senderAddress = "VM-SPAMCO-$suffix",
                normalizedSender = "VM-SPAMCO-$suffix",
                complaintExcerpt = "Instant loan offer #$suffix",
                dispatchedPayload = "Instant loan offer #$suffix, VM-SPAMCO-$suffix, 25/12/26",
                status = Trai1909ReportStatus.ACKNOWLEDGED,
                carrierReferenceId = "TRAI-$suffix",
                createdAtEpochMillis = 1_796_400_000_000L + index,
                updatedAtEpochMillis = 1_796_400_100_000L + index,
                acknowledgedAtEpochMillis = 1_796_400_100_000L + index,
            )
        }
}
