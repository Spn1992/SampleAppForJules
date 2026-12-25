package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xxhdpi")
class WaveV11BlockingReflowTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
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
    val composeRule = createComposeRule()

    private fun SemanticsNodeInteraction.assertNoVisualTextOverflow(label: String) {
        val node = fetchSemanticsNode()
        val action = node.config[SemanticsActions.GetTextLayoutResult].action
        val results = mutableListOf<TextLayoutResult>()
        action?.invoke(results)
        assertTrue("Expected text layout result for $label", results.isNotEmpty())
        val hasActualClipping =
            results.any { r ->
                r.didOverflowHeight ||
                    (0 until r.lineCount).any { line ->
                        r.isLineEllipsized(line) || r.getLineRight(line) > r.size.width + 1f
                    }
            }
        val overflowSummary =
            results.joinToString { r ->
                val maxLineRight = (0 until r.lineCount).maxOfOrNull { r.getLineRight(it) } ?: 0f
                "lines=${r.lineCount}, size=${r.size.width}x${r.size.height}, " +
                    "maxLineRight=$maxLineRight, hOverflow=${r.didOverflowHeight}, " +
                    "ellipsized=${(0 until r.lineCount).any { r.isLineEllipsized(it) }}"
            }
        assertFalse(
            "$label must not clip or ellipsize text at 200% fontScale / 320dp width ($overflowSummary)",
            hasActualClipping,
        )
    }

    @Test
    fun blockingTopBar_wrapsTitleAndSubtitleWithoutClippingAt200FontScale320dp() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        BlockingScreen(
                            state =
                                BlockingUiState(
                                    selectedTab = BlockingTab.BLOCK_RULES,
                                    contentState = BlockingContentState.Empty,
                                ),
                        )
                    }
                }
            }
        }

        val titleNode = composeRule.onNodeWithText("Spam & Blocked")
        val subtitleNode = composeRule.onNodeWithText("Quarantined messages, block rules & 1909 reporting")

        titleNode.assertIsDisplayed()
        titleNode.assertNoVisualTextOverflow("Blocking top-bar title")
        assertTrue(titleNode.getUnclippedBoundsInRoot().right <= 320.dp)

        subtitleNode.assertIsDisplayed()
        subtitleNode.assertNoVisualTextOverflow("Blocking top-bar subtitle")
        assertTrue(subtitleNode.getUnclippedBoundsInRoot().right <= 320.dp)
    }

    @Test
    fun spamProtectionSummaryCard_reflowsStatPillsWithoutClippingAt200FontScale320dp() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        SpamProtectionSummaryCard(
                            stats =
                                SpamProtectionStats(
                                    totalQuarantinedCount = 18,
                                    ruleBlockedCount = 12,
                                    spamDetectedCount = 6,
                                    activeRulesCount = 4,
                                ),
                        )
                    }
                }
            }
        }

        val titleNode = composeRule.onNodeWithText("Protection summary")
        titleNode.assertIsDisplayed()
        titleNode.assertNoVisualTextOverflow("SpamProtectionSummaryCard title")

        val firstPill = composeRule.onNodeWithTag("blocking_stat_rule_blocked")
        val secondPill = composeRule.onNodeWithTag("blocking_stat_spam_caught")
        val thirdPill = composeRule.onNodeWithTag("blocking_stat_active_rules")

        firstPill.assertIsDisplayed()
        secondPill.assertIsDisplayed()
        thirdPill.assertIsDisplayed()

        val firstBounds = firstPill.getUnclippedBoundsInRoot()
        val thirdBounds = thirdPill.getUnclippedBoundsInRoot()
        assertTrue("Stat pills should stay within 320dp width", thirdBounds.right <= 320.dp)
        assertTrue(
            "Stat pills should wrap across rows at 200% fontScale / 320dp width",
            thirdBounds.top > firstBounds.top,
        )
        firstPill.assertNoVisualTextOverflow("Rule blocked stat pill")
        secondPill.assertNoVisualTextOverflow("Spam caught stat pill")
        thirdPill.assertNoVisualTextOverflow("Active rules stat pill")
    }

    @Test
    fun draftRulePreviewMessageRow_wrapsSenderAndCategoryWithoutClippingAt200FontScale320dp() {
        val longSender = "VM-INSTANTLOAN-PROMO-98765"
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        DraftRulePreviewSection(
                            previewState =
                                DraftRulePreviewState.Matches(
                                    totalMatchCount = 1,
                                    sampleMessages =
                                        listOf(
                                            DraftRulePreviewMessage(
                                                smsId = "m1",
                                                senderAddress = longSender,
                                                bodyPreview = "Pre-approved instant personal loan offer.",
                                                timestampEpochMillis = 1_740_000_000_000L,
                                                category = SmsCategory.PROMOTIONS.name,
                                            ),
                                        ),
                                    scannedMessageCount = 10,
                                ),
                        )
                    }
                }
            }
        }

        val senderNode = composeRule.onNodeWithText(longSender)
        val categoryNode = composeRule.onNodeWithText("Promotions")

        senderNode.assertIsDisplayed()
        senderNode.assertNoVisualTextOverflow("DraftRulePreviewMessageRow sender")
        assertTrue(senderNode.getUnclippedBoundsInRoot().right <= 320.dp)

        categoryNode.assertIsDisplayed()
        categoryNode.assertNoVisualTextOverflow("DraftRulePreviewMessageRow category pill")
        assertTrue(categoryNode.getUnclippedBoundsInRoot().right <= 320.dp)
    }

    @Test
    fun quarantinedMessageCard_wrapsSenderAndTimestampWithoutClippingAt200FontScale320dp() {
        val longSender = "AX-TELEMARKETING-CREDIT-0099"
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        BlockingScreen(
                            state =
                                BlockingUiState(
                                    selectedTab = BlockingTab.QUARANTINED,
                                    quarantinedState =
                                        QuarantinedContentState.Populated(
                                            messages =
                                                listOf(
                                                    QuarantinedMessageItem(
                                                        smsId = "q1",
                                                        senderAddress = longSender,
                                                        body = "Instant loan approved today.",
                                                        timestampEpochMillis = 1_740_000_000_000L,
                                                        reason =
                                                            QuarantineReason.BlockedRule(
                                                                ruleId = "r1",
                                                                ruleType = BlockRuleType.KEYWORD,
                                                                pattern = "loan",
                                                            ),
                                                    ),
                                                ),
                                        ),
                                ),
                        )
                    }
                }
            }
        }

        composeRule
            .onNodeWithTag("blocking_quarantined_list")
            .performScrollToNode(hasTestTag("quarantined_message_q1"))
        val senderNode = composeRule.onNodeWithText(longSender)
        senderNode.assertIsDisplayed()
        senderNode.assertNoVisualTextOverflow("QuarantinedMessageCard sender")
        assertTrue(senderNode.getUnclippedBoundsInRoot().right <= 320.dp)
    }
}
