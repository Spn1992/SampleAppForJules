package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveR3InboxA11yAndRecoveryTest {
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

    @Test
    fun liveConversationFormatters_respectProvidedLocale() {
        val sampleMillis = Instant.parse("2026-05-15T14:30:00Z").toEpochMilli()
        val usTime = LiveConversationViewModel.formatBubbleTime(sampleMillis, ZoneOffset.UTC, Locale.US)
        val jpTime = LiveConversationViewModel.formatBubbleTime(sampleMillis, ZoneOffset.UTC, Locale.JAPAN)
        assertNotEquals(usTime, jpTime)

        val today = LocalDate.of(2026, 6, 1)
        val usDay = LiveConversationViewModel.formatDaySeparatorLabel(sampleMillis, today, Locale.US)
        val frDay = LiveConversationViewModel.formatDaySeparatorLabel(sampleMillis, today, Locale.FRANCE)
        assertNotEquals(usDay, frDay)
    }

    @Test
    fun moveMessageBottomSheet_exposesButtonAndRadioSemantics() {
        val header = TraiHeaderParser.parse("AX-HDFCBK-S")
        val decision =
            ClassificationDecision(
                messageId = "msg-1",
                category = SmsCategory.TRANSACTIONS,
                labels = emptySet(),
                transactionScore = 0.9,
                promotionScore = 0.1,
                confidence = 0.9,
                traiHeader = header,
                normalizedTemplateHash = "tpl-1",
                winningRuleId = "rule-txn",
                rulePackVersion = "1.0",
                whyIsThisHere =
                    WhyIsThisHereInfo(
                        traiSuffix = header.suffix,
                        traiSignalSummary = "Service header detected",
                        traiPriorWeight = 0.6,
                        winningRuleId = "rule-txn",
                        winningSignalSummary = "Bank debit alert detected",
                        compactCardSummary = "Bank debit alert detected",
                        passbookNote = "",
                    ),
            )
        composeRule.setContent {
            MySmsTheme {
                MoveMessageBottomSheetContent(
                    senderDisplay = "HDFCBK",
                    decision = decision,
                    selectedDestination = SmsCategory.PROMOTIONS,
                    selectedScope = RuleScope.SIMILAR_MESSAGES,
                    onWhyCardClick = {},
                    onSelectDestination = {},
                    onSelectScope = {},
                    onPrimaryMoveClick = {},
                    onJustThisMessageClick = {},
                )
            }
        }

        composeRule
            .onNodeWithTag("why_is_this_here_card")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertNoDescendantContentDescriptions("why_is_this_here_card")
        composeRule
            .onNodeWithTag("radio_card_similar")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
        composeRule
            .onNodeWithTag("radio_card_all_non_otp")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
    }

    @Test
    fun conversationScreen_mmsStatusBannerShowsRetryActionWhenReplyCanRetry() {
        var retryCount = 0
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+919876543210"),
                            messages = emptyList(),
                            selectedMessageId = null,
                            activeSheetMode = ActiveSheetMode.NONE,
                            replyDraft = "Draft preserved",
                            mmsStatusMessage = "Failed to send message. Your draft was preserved so you can retry.",
                            canRetryReplySend = true,
                        ),
                    onBackClick = {},
                    onSendReply = { retryCount += 1 },
                )
            }
        }

        composeRule
            .onNodeWithTag("conversation_mms_status_retry_button")
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, retryCount)
    }

    private fun assertNoDescendantContentDescriptions(tag: String) {
        val node =
            composeRule
                .onNodeWithTag(tag, useUnmergedTree = true)
                .fetchSemanticsNode()
        val childDescriptions =
            node
                .collectDescendants()
                .mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription) }
                .flatten()
        assertTrue(
            "Decorative icon inside $tag must have contentDescription = null, got: $childDescriptions",
            childDescriptions.isEmpty(),
        )
    }

    private fun SemanticsNode.collectDescendants(): List<SemanticsNode> =
        children.flatMap { child -> listOf(child) + child.collectDescendants() }
}
