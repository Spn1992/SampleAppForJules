package com.mysmsapp.privatesms.feature.inbox

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ConversationFailedSendBannerUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun singleFailedMessageBanner_showsRetryAction_scopesPoliteLiveRegion_andEnforces48dpTargets() {
        var viewClicks = 0
        var retryClicks = 0
        val summary =
            FailedSendSummaryUiState(
                failedMessages =
                    listOf(
                        FailedSendMessageEntryUiModel(
                            messageId = "sms:1",
                            providerUri = "content://sms/1",
                            timestampEpochMillis = 1_766_000_000_000L,
                        ),
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationFailedSendBanner(
                    summary = summary,
                    onViewClick = { viewClicks += 1 },
                    onRetryClick = { retryClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("conversation_failed_send_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithTag("conversation_failed_send_banner_text")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithText("1 message not sent").assertIsDisplayed()

        composeRule
            .onNodeWithTag("conversation_failed_send_view_btn")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()

        composeRule
            .onNodeWithTag("conversation_failed_send_retry_btn")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()

        composeRule.onNodeWithText("Retry").assertIsDisplayed()
        assertEquals(1, viewClicks)
        assertEquals(1, retryClicks)
    }

    @Test
    fun multipleFailedMessagesBanner_showsRetryAllAndDisablesButtonWhileRetrying() {
        val retryingSummary =
            FailedSendSummaryUiState(
                failedMessages =
                    listOf(
                        FailedSendMessageEntryUiModel(
                            messageId = "sms:2",
                            providerUri = "content://sms/2",
                            timestampEpochMillis = 1_766_000_002_000L,
                        ),
                        FailedSendMessageEntryUiModel(
                            messageId = "mms:3",
                            providerUri = "content://mms/3",
                            timestampEpochMillis = 1_766_000_001_000L,
                            isMms = true,
                        ),
                    ),
                isRetrying = true,
                retryAttemptedCount = 1,
                retryTotalCount = 2,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationFailedSendBanner(
                    summary = retryingSummary,
                    onViewClick = {},
                    onRetryClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Retrying 1 of 2…").assertIsDisplayed()
        composeRule.onNodeWithText("Retry all").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_failed_send_retry_btn").assertIsNotEnabled()
        composeRule.onNodeWithTag("conversation_failed_send_view_btn").assertIsEnabled()

        val pluralViewCd =
            composeRule
                .onNodeWithTag("conversation_failed_send_view_btn")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.firstOrNull()
                .orEmpty()
        assertTrue(
            "Plural View button accessible name must start with 'View', got: $pluralViewCd",
            pluralViewCd.startsWith("View"),
        )
    }

    @Test
    fun singularViewButtonAccessibleName_startsWithView() {
        val summary =
            FailedSendSummaryUiState(
                failedMessages =
                    listOf(
                        FailedSendMessageEntryUiModel(
                            messageId = "sms:10",
                            providerUri = "content://sms/10",
                            timestampEpochMillis = 1_766_000_000_000L,
                        ),
                    ),
            )
        composeRule.setContent {
            MySmsTheme {
                ConversationFailedSendBanner(
                    summary = summary,
                    onViewClick = {},
                    onRetryClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        val viewCd =
            composeRule
                .onNodeWithTag("conversation_failed_send_view_btn")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.firstOrNull()
                .orEmpty()
        assertTrue(
            "Singular View button accessible name must start with 'View', got: $viewCd",
            viewCd.startsWith("View"),
        )
    }

    @Test
    fun bannerAt320dpAnd200PercentFontScale_wrapsStatusTextAndKeepsActionsWithinBounds() {
        val summary =
            FailedSendSummaryUiState(
                failedMessages =
                    listOf(
                        FailedSendMessageEntryUiModel(
                            messageId = "sms:20",
                            providerUri = "content://sms/20",
                            timestampEpochMillis = 1_766_000_002_000L,
                        ),
                        FailedSendMessageEntryUiModel(
                            messageId = "mms:21",
                            providerUri = "content://mms/21",
                            timestampEpochMillis = 1_766_000_001_000L,
                            isMms = true,
                        ),
                    ),
            )
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        ConversationFailedSendBanner(
                            summary = summary,
                            onViewClick = {},
                            onRetryClick = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val bannerBounds = composeRule.onNodeWithTag("conversation_failed_send_banner").assertIsDisplayed().getUnclippedBoundsInRoot()
        val statusBounds = composeRule.onNodeWithTag("conversation_failed_send_banner_text").assertIsDisplayed().getUnclippedBoundsInRoot()
        val viewBounds =
            composeRule
                .onNodeWithTag("conversation_failed_send_view_btn")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        val retryBounds =
            composeRule
                .onNodeWithTag("conversation_failed_send_retry_btn")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()

        composeRule.onNodeWithText("2 messages not sent").assertIsDisplayed()
        assertTrue("Status text clipped horizontally: $statusBounds vs $bannerBounds", statusBounds.right <= bannerBounds.right)
        assertTrue("View button must stack below status text: $viewBounds vs $statusBounds", viewBounds.top >= statusBounds.bottom)
        assertTrue("View button clipped past banner right edge: $viewBounds vs $bannerBounds", viewBounds.right <= bannerBounds.right)
        assertTrue("Retry button clipped past banner right edge: $retryBounds vs $bannerBounds", retryBounds.right <= bannerBounds.right)
    }

    @Test
    fun conversationMoveRuleScreen_rendersFailedSendBannerAlongsideBubbleRetryFooter() {
        var bannerViewInvoked = 0
        var bannerRetryInvoked = 0
        val uiState =
            buildFailedBannerScreenUiState(
                onViewFailedMessage = { bannerViewInvoked += 1 },
                onRetryAllFailedMessages = { bannerRetryInvoked += 1 },
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = uiState,
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_failed_send_banner").assertIsDisplayed()
        if (System.getenv("CAPTURE_FAILED_BANNER_SCREENSHOT") == "true" ||
            System.getProperty("captureFailedBannerScreenshot") == "true"
        ) {
            val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
            FileOutputStream(File("/tmp/conversation_failed_send_banner.png")).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }
        composeRule.onNodeWithTag("conversation_failed_send_view_btn").performClick()
        composeRule.onNodeWithTag("conversation_failed_send_retry_btn").performClick()
        assertEquals(1, bannerViewInvoked)
        assertEquals(1, bannerRetryInvoked)
        // Per-bubble retry control remains intact
        composeRule.onNodeWithTag("outbound_sms_bubble_sms:77").assertIsDisplayed()
    }

    private fun buildFailedBannerScreenUiState(
        onViewFailedMessage: () -> Unit,
        onRetryAllFailedMessages: () -> Unit,
    ): ConversationMoveUiState {
        val header = TraiHeaderParser.parse("+919876543210")
        return ConversationMoveUiState(
            threadHeader = header,
            messages = listOf(buildFailedSmsMessage()),
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            outboundMetaByMessageId =
                mapOf(
                    "sms:77" to
                        OutboundMessageMeta(
                            providerUri = "content://sms/77",
                            status = OutboundMessageStatus.FAILED,
                        ),
                ),
            failedSendSummary =
                FailedSendSummaryUiState(
                    failedMessages =
                        listOf(
                            FailedSendMessageEntryUiModel(
                                messageId = "sms:77",
                                providerUri = "content://sms/77",
                                timestampEpochMillis = 1_766_000_010_000L,
                            ),
                        ),
                ),
            actionBridge =
                ConversationActionBridge(
                    onToggleMuteChat = {},
                    onSelectNotificationMode = {},
                    onSnoozeChat = {},
                    onClearChatSnooze = {},
                    onScheduleRemindMe = { _, _ -> },
                    onReportNotSpam = {},
                    onEmptySpam = {},
                    onSetCustomScheduleEpochMillis = {},
                    onEditScheduledMessage = { _, _, _ -> },
                    onSendScheduledMessageNow = {},
                    onCancelScheduledMessage = {},
                    onSelectChatThemeColor = {},
                    onViewFailedMessage = onViewFailedMessage,
                    onRetryAllFailedMessages = onRetryAllFailedMessages,
                ),
        )
    }

    private fun buildFailedSmsMessage(): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse("+919876543210")
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = "sms:77",
                    sender = "+919876543210",
                    body = "Are you free tonight?",
                    timestampEpochMs = 1_766_000_010_000L,
                    formattedTime = "10:00 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = "sms:77",
                    category = SmsCategory.PERSONAL,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 1.0,
                    traiHeader = header,
                    normalizedTemplateHash = "hash-sms-77",
                    winningRuleId = "rule-personal",
                    rulePackVersion = "1.0.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Personal sender",
                            traiPriorWeight = 0.0,
                            winningRuleId = "rule-personal",
                            winningSignalSummary = "Personal message",
                            compactCardSummary = "Personal",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )
    }
}
