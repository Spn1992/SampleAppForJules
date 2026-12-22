package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.provider.Telephony
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.mms.carrier.LongSmsToMmsPolicy
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsRadioTransport
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.lang.reflect.Proxy
import java.time.ZoneId
import javax.crypto.KeyGenerator
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN133SwipeToReplyAndInlineQuotesTest {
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
    fun formatAndParseInlineQuote_handlesTruncationTransliterationAndFalsePositives() {
        val longOriginal = "Line one\nLine two " + "x".repeat(150)
        val prefix = SmsInlineQuoteSupport.formatInlineQuotePrefix(longOriginal)
        assertTrue(prefix.startsWith("> \"Line one Line two "))
        assertTrue(prefix.endsWith("...\""))

        val target =
            QuotedReplyTarget(
                messageId = "sms:1",
                senderLabel = "Priya",
                previewText = "Meet at \u201Cna\u00EFve\u201D \u2014 7?",
            )
        val smsBody =
            SmsInlineQuoteSupport.composeOutboundReplyBody(
                draft = "On my way!",
                quotedReplyTarget = target,
                activeSignature = "Sent from MySMS",
                simpleCharactersEnabled = true,
                isMms = false,
            )
        assertEquals("> \"Meet at \"naive\" - 7?\"\nOn my way!\nSent from MySMS", smsBody)

        val mmsBody =
            SmsInlineQuoteSupport.composeOutboundReplyBody(
                draft = "On my way!",
                quotedReplyTarget = target,
                activeSignature = null,
                simpleCharactersEnabled = true,
                isMms = true,
            )
        assertEquals("> \"Meet at \u201Cna\u00EFve\u201D \u2014 7?\"\nOn my way!", mmsBody)

        val parsedStraight = SmsInlineQuoteSupport.parseInlineQuotedMessage(smsBody)
        assertNotNull(parsedStraight)
        assertEquals("Meet at \"naive\" - 7?", parsedStraight?.quotedText)
        assertEquals("On my way!\nSent from MySMS", parsedStraight?.replyBody)

        val parsedCurly = SmsInlineQuoteSupport.parseInlineQuotedMessage("> \u201CAre we still on?\u201D\nYes!")
        assertNotNull(parsedCurly)
        assertEquals("Are we still on?", parsedCurly?.quotedText)
        assertEquals("Yes!", parsedCurly?.replyBody)

        val parsedAttachmentOnly = SmsInlineQuoteSupport.parseInlineQuotedMessage("> \"Attachment\"")
        assertNotNull(parsedAttachmentOnly)
        assertEquals("Attachment", parsedAttachmentOnly?.quotedText)
        assertEquals("", parsedAttachmentOnly?.replyBody)

        assertNull(SmsInlineQuoteSupport.parseInlineQuotedMessage("> 100 INR debited\nThanks"))
        assertNull(SmsInlineQuoteSupport.parseInlineQuotedMessage("Regular SMS without quote"))
    }

    @Test
    fun findQuotedOriginalMessageId_matchesExactTruncatedTransliteratedAndAttachmentMessages() {
        val header = TraiHeaderParser.parse("+919876543210")
        val longText = "Project kickoff agenda: " + "discuss milestones ".repeat(10)
        val messages =
            listOf(
                sampleEvaluated("sms:1", "+919876543210", "Meet at \u201Cna\u00EFve\u201D \u2014 7?", header),
                sampleEvaluated("sms:2", "+919876543210", longText, header),
                sampleEvaluated("mms:3", "+919876543210", "", header),
                sampleEvaluated("sms:4", "You", "> \"Meet at \"naive\" - 7?\"\nSee you!", header),
            )
        val mmsMeta = mapOf("mms:3" to createTestMmsMeta(mmsId = 3L, partId = 30L, filename = "photo.jpg"))

        assertEquals(
            "sms:1",
            SmsInlineQuoteSupport.findQuotedOriginalMessageId(
                quotedText = "Meet at \"naive\" - 7?",
                currentMessageId = "sms:4",
                messages = messages,
                mmsMetaByMessageId = mmsMeta,
            ),
        )
        val truncatedQuote =
            SmsInlineQuoteSupport
                .parseInlineQuotedMessage(SmsInlineQuoteSupport.formatInlineQuotePrefix(longText))!!
                .quotedText
        assertEquals(
            "sms:2",
            SmsInlineQuoteSupport.findQuotedOriginalMessageId(
                quotedText = truncatedQuote,
                currentMessageId = "sms:4",
                messages = messages,
                mmsMetaByMessageId = mmsMeta,
            ),
        )
        assertEquals(
            "mms:3",
            SmsInlineQuoteSupport.findQuotedOriginalMessageId(
                quotedText = "Attachment",
                currentMessageId = "sms:4",
                messages = messages,
                mmsMetaByMessageId = mmsMeta,
                attachmentFallbackLabels = setOf("Attachment"),
            ),
        )
    }

    @Test
    fun viewModel_sendQuotedSms_preservesQuoteOnFailureAndClearsOnSuccess() {
        WaveV22InboxSmsRecoveryAndSendDelayTest.InMemorySmsContentProvider.reset()
        Robolectric
            .buildContentProvider(WaveV22InboxSmsRecoveryAndSendDelayTest.InMemorySmsContentProvider::class.java)
            .create("sms")
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val repository = ScopedInboxRepository(database, ioDispatcher = Dispatchers.Unconfined)
            val threadRepo = createSingleInboundThreadRepo(threadId = 10L, body = "Are we still on for 7?")
            val sentBodies = mutableListOf<String>()
            var shouldFailNext = true
            val custodyHandler =
                createRecordingCustodyHandler(context) { body ->
                    sentBodies.add(body)
                    if (shouldFailNext) throw SecurityException("simulated failure")
                }
            val viewModel =
                LiveConversationViewModel(
                    scopedInboxRepository = repository,
                    telephonyThreadRepository = threadRepo,
                    outboundSmsCustodyHandler = custodyHandler,
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )
            viewModel.bindConversation(senderAddress = "+919876543210", threadId = 10L)
            val target = QuotedReplyTarget("sms:1", "Priya", "Are we still on for 7?")
            viewModel.onSetQuotedReply(target)
            viewModel.onReplyDraftChanged("Yes, see you there!")
            assertEquals(target, viewModel.uiState.value.activeQuotedReply)

            // Failure must preserve BOTH draft and activeQuotedReply (Golden Message Safety).
            viewModel.onSendReply()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals("> \"Are we still on for 7?\"\nYes, see you there!", sentBodies.last())
            assertEquals("Yes, see you there!", viewModel.replyDraftState.value.draft)
            assertEquals(target, viewModel.uiState.value.activeQuotedReply)

            // Retry succeeds and clears BOTH draft and activeQuotedReply.
            shouldFailNext = false
            viewModel.onSendReply()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals("", viewModel.replyDraftState.value.draft)
            assertEquals("", viewModel.uiState.value.replyDraft)
            assertNull(viewModel.uiState.value.activeQuotedReply)
        } finally {
            database.close()
        }
    }

    @Test
    fun viewModel_quotedReplyLengthCountsTowardAutoMmsThresholdAndPreservesQuoteOnMmsFailure() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val repository = ScopedInboxRepository(database, ioDispatcher = Dispatchers.Unconfined)
            val longQuoted = "Long quoted message " + "a".repeat(100)
            val threadRepo = createSingleInboundThreadRepo(threadId = 11L, body = longQuoted)
            val mmsRequests = mutableListOf<OutboundMmsRequest>()
            val viewModel =
                LiveConversationViewModel(
                    scopedInboxRepository = repository,
                    telephonyThreadRepository = threadRepo,
                    outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                    mmsTransportCoordinator = createFailingMmsCoordinator(mmsRequests),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )
            viewModel.bindConversation(senderAddress = "+919876543210", threadId = 11L)
            val target = QuotedReplyTarget("sms:1", "Priya", longQuoted)
            viewModel.onSetQuotedReply(target)
            val replyDraft = "Reply body " + "b".repeat(50)
            viewModel.onReplyDraftChanged(replyDraft)

            val combined =
                SmsInlineQuoteSupport.composeOutboundReplyBody(
                    draft = replyDraft,
                    quotedReplyTarget = target,
                    activeSignature = null,
                    simpleCharactersEnabled = false,
                    isMms = false,
                )
            val carrierConfig = MmsCarrierConfig(subscriptionId = 1, smsToMmsTextThreshold = 2)
            assertTrue(
                "Expected quote + draft to reach 2 SMS segments",
                LongSmsToMmsPolicy.evaluate(combined, carrierConfig).shouldConvertToMms,
            )
            assertTrue(
                "Draft alone should remain within 1 SMS segment",
                !LongSmsToMmsPolicy.evaluate(replyDraft, carrierConfig).shouldConvertToMms,
            )

            // Verify MMS send failure preserves draft and quote target.
            viewModel.onToggleSubjectFieldVisibility()
            viewModel.onReplySubjectChanged("Agenda")
            viewModel.onSendReply()
            assertEquals(1, mmsRequests.size)
            assertTrue(
                mmsRequests
                    .single()
                    .textBody
                    .orEmpty()
                    .startsWith("> \"Long quoted message "),
            )
            assertEquals(target, viewModel.uiState.value.activeQuotedReply)
            assertEquals("Reply body " + "b".repeat(50), viewModel.replyDraftState.value.draft)
        } finally {
            database.close()
        }
    }

    @Test
    fun viewModel_scheduleQuotedSms_preservesQuoteOnFailureAndClearsOnSuccess() =
        runBlocking {
            var shouldFail = true
            withScheduledQuoteViewModel(threadId = 12L, body = "Dinner at 8?", shouldFail = { shouldFail }) { vm, db ->
                val target = QuotedReplyTarget("sms:1", "Priya", "Dinner at 8?")
                vm.onSetQuotedReply(target)
                vm.onReplyDraftChanged("Sounds great!")
                vm.confirmScheduleReply(nowMs = 1_765_000_000_000L)
                assertEquals(target, vm.uiState.value.activeQuotedReply)
                assertEquals("Sounds great!", vm.replyDraftState.value.draft)
                assertTrue(db.allScheduledMessages().isEmpty())

                shouldFail = false
                vm.confirmScheduleReply(nowMs = 1_765_000_000_000L)
                val scheduled = db.allScheduledMessages().single()
                assertFalse(scheduled.isMms)
                assertEquals("> \"Dinner at 8?\"\nSounds great!", scheduled.bodyText)
                assertNull(vm.uiState.value.activeQuotedReply)
                assertEquals("", vm.replyDraftState.value.draft)
                assertEquals("", vm.uiState.value.replyDraft)
            }
        }

    @Test
    fun viewModel_scheduleQuotedMms_composesQuoteAndClearsOnSuccess() =
        runBlocking {
            val body = "Meet at \u201Cna\u00EFve\u201D \u2014 7?"
            withScheduledQuoteViewModel(threadId = 13L, body = body) { vm, db ->
                val target = QuotedReplyTarget("sms:1", "Priya", body)
                vm.onSetQuotedReply(target)
                vm.onToggleSubjectFieldVisibility()
                vm.onReplySubjectChanged("Plans")
                vm.onReplyDraftChanged("See you there!")
                vm.confirmScheduleReply(nowMs = 1_765_000_000_000L)

                vm.onSetQuotedReply(target)
                vm.onToggleSubjectFieldVisibility()
                vm.onReplySubjectChanged("Reminder")
                vm.confirmScheduleReply(nowMs = 1_765_000_060_000L)

                val scheduled = db.allScheduledMessages()
                assertEquals(2, scheduled.size)
                assertTrue(scheduled.all { it.isMms })
                assertEquals("> \"$body\"\nSee you there!", scheduled.first { it.mmsSubject == "Plans" }.bodyText)
                assertEquals("> \"$body\"", scheduled.first { it.mmsSubject == "Reminder" }.bodyText)
                assertNull(vm.uiState.value.activeQuotedReply)
            }
        }

    @Test
    fun viewModel_rebindConversation_clearsActiveQuotedReply() =
        runBlocking {
            withScheduledQuoteViewModel(threadId = 14L, body = "Thread A message") { vm, _ ->
                val target = QuotedReplyTarget("sms:1", "Priya", "Thread A message")
                vm.onSetQuotedReply(target)
                assertEquals(target, vm.uiState.value.activeQuotedReply)
                vm.bindConversation(senderAddress = "+919811112222", threadId = 15L)
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                assertNull(vm.uiState.value.activeQuotedReply)
            }
        }

    @Test
    fun swipeInboundAndOutboundBubbles_showsDismissibleBannerAndUpdatesSegmentCounter() {
        val header = TraiHeaderParser.parse("+919876543210")
        val incoming = sampleEvaluated("sms:1", "+919876543210", "Can you send the invoice?", header)
        val outgoing = sampleEvaluated("sms:2", "You", "Sure, sending it now.", header)
        val uiState =
            ConversationMoveUiState(
                threadHeader = header,
                contactDisplayName = "Priya",
                messages = listOf(incoming, outgoing),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                outboundMetaByMessageId =
                    mapOf(
                        "sms:2" to OutboundMessageMeta("content://sms/2", OutboundMessageStatus.SENT, "SIM 1"),
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = uiState)
            }
        }

        // Swipe inbound bubble right past threshold.
        composeRule.onNodeWithTag("sms_bubble_sms:1").performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_quoted_reply_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Replying to Priya").assertIsDisplayed()
        composeRule.onAllNodesWithText("Can you send the invoice?").assertCountEquals(2)

        // Verify segment counter accounts for the quote prefix length.
        val expectedPrefix = SmsInlineQuoteSupport.formatInlineQuotePrefix("Can you send the invoice?")
        val expectedSummary = SmsSegmentCounter.calculate(expectedPrefix).formatUserSummary(includeRemaining = true)
        composeRule.onNodeWithText(expectedSummary).assertIsDisplayed()

        // Dismiss button meets 48dp minimum touch target and clears the banner in one tap.
        composeRule
            .onNodeWithTag("conversation_quoted_reply_dismiss_button")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_quoted_reply_banner").assertDoesNotExist()

        // Swipe outbound bubble left past threshold -> "Replying to You".
        composeRule.onNodeWithTag("outbound_sms_bubble_sms:2").performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_quoted_reply_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Replying to You").assertIsDisplayed()
    }

    @Test
    fun scheduleSheet_segmentSummaryIncludesActiveInlineQuotePrefix() {
        val header = TraiHeaderParser.parse("+919876543210")
        val incoming = sampleEvaluated("sms:1", "+919876543210", "Can you send the invoice?", header)
        val target = QuotedReplyTarget("sms:1", "Priya", "Can you send the invoice?")
        val draft = "Sure, sending it tonight."
        var screenState by mutableStateOf(
            ConversationMoveUiState(
                threadHeader = header,
                contactDisplayName = "Priya",
                messages = listOf(incoming),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                replyDraft = draft,
                activeQuotedReply = target,
                showScheduleSheet = true,
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = screenState)
            }
        }
        composeRule.waitForIdle()

        val quotedComposed =
            SmsInlineQuoteSupport.composeOutboundReplyBody(
                draft = draft,
                quotedReplyTarget = target,
                activeSignature = null,
                simpleCharactersEnabled = false,
                isMms = false,
            )
        val expectedQuotedSummary =
            "${screenState.selectedSimChipLabel} · ${SmsSegmentCounter.calculate(
                quotedComposed,
            ).formatUserSummary(includeRemaining = true)}"
        val unquotedSummary =
            "${screenState.selectedSimChipLabel} · ${SmsSegmentCounter.calculate(draft).formatUserSummary(includeRemaining = true)}"
        assertTrue(expectedQuotedSummary != unquotedSummary)
        composeRule.onNodeWithText(expectedQuotedSummary).assertIsDisplayed()

        // Clearing activeQuotedReply updates the schedule sheet segment summary back to draft-only length.
        composeRule.runOnIdle {
            screenState = screenState.copy(activeQuotedReply = null)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(unquotedSummary).assertIsDisplayed()
    }

    @Test
    fun messageActionBarReplyAndTalkBackCustomAction_openQuoteBannerIncludingAttachmentFallback() {
        val header = TraiHeaderParser.parse("+919876543210")
        val mmsAttachmentOnly = sampleEvaluated("mms:10", "+919876543210", "", header)
        val outgoing = sampleEvaluated("sms:11", "You", "Thanks!", header)
        var screenState by mutableStateOf(
            ConversationMoveUiState(
                threadHeader = header,
                contactDisplayName = "Aarav",
                messages = listOf(mmsAttachmentOnly, outgoing),
                selectedMessageId = "mms:10",
                activeSheetMode = ActiveSheetMode.MESSAGE_ACTION_BAR,
                outboundMetaByMessageId =
                    mapOf(
                        "sms:11" to OutboundMessageMeta("content://sms/11", OutboundMessageStatus.SENT, "SIM 1"),
                    ),
                mmsMetaByMessageId = mapOf("mms:10" to createTestMmsMeta(10L, 100L, "receipt.jpg")),
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = screenState,
                    onDismissSheet = {
                        screenState = screenState.copy(activeSheetMode = ActiveSheetMode.NONE, selectedMessageId = null)
                    },
                )
            }
        }

        // MessageActionBar exposes Reply button with >= 48dp height and opens quote banner with Attachment fallback.
        composeRule
            .onNodeWithTag("message_action_reply")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_quoted_reply_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Replying to Aarav").assertIsDisplayed()
        composeRule.onNodeWithText("Attachment").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_quoted_reply_dismiss_button").performClick()
        composeRule.waitForIdle()

        // Verify TalkBack custom accessibility action "Reply" exists and works on both inbound and outbound bubbles.
        assertNotNull(findCustomAction("sms_bubble_mms:10", "Reply"))
        val outboundReplyAction = findCustomAction("outbound_sms_bubble_sms:11", "Reply")
        assertNotNull("Expected Reply custom accessibility action on outbound bubble", outboundReplyAction)
        composeRule.runOnIdle { assertTrue(outboundReplyAction!!.action()) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_quoted_reply_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Replying to You").assertIsDisplayed()
    }

    @Test
    fun tappingRenderedQuoteCard_scrollsToAndHighlightsOriginalMessage() {
        val header = TraiHeaderParser.parse("+919876543210")
        val messages =
            buildList {
                add(sampleEvaluated("sms:1", "+919876543210", "Original flight confirmation PNR 9981", header))
                for (index in 2..25) {
                    add(sampleEvaluated("sms:$index", "+919876543210", "Filler message #$index", header))
                }
                add(
                    sampleEvaluated(
                        "sms:26",
                        "You",
                        "> \"Original flight confirmation PNR 9981\"\nGot it, thanks!",
                        header,
                    ),
                )
            }
        val uiState =
            ConversationMoveUiState(
                threadHeader = header,
                contactDisplayName = "Priya",
                messages = messages,
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                outboundMetaByMessageId =
                    mapOf(
                        "sms:26" to OutboundMessageMeta("content://sms/26", OutboundMessageStatus.SENT, "SIM 1"),
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(640.dp)) {
                    ConversationMoveRuleScreen(state = uiState)
                }
            }
        }
        composeRule.waitForIdle()

        val quoteCard = composeRule.onNodeWithTag("quoted_message_card_sms:26")
        quoteCard.assertIsDisplayed()
        quoteCard.assertHeightIsAtLeast(48.dp)
        val contentDesc = quoteCard.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString(" ")
        assertTrue(contentDesc.contains("Original flight confirmation PNR 9981"))

        quoteCard.performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Original flight confirmation PNR 9981").assertIsDisplayed()
    }

    @Test
    fun resolveQuotedOriginalMessageIds_matchesFindQuotedOriginalMessageIdParityAcrossEdgeCases() {
        val header = TraiHeaderParser.parse("+919876543210")
        val longText = "Project kickoff agenda: " + "discuss milestones ".repeat(10)
        val truncatedAscii =
            SmsInlineQuoteSupport
                .parseInlineQuotedMessage(SmsInlineQuoteSupport.formatInlineQuotePrefix(longText))!!
                .quotedText
        val truncatedUnicode = truncatedAscii.removeSuffix("...") + "\u2026"
        val messages =
            listOf(
                sampleEvaluated("sms:1", "+919876543210", "Meet at \u201Cna\u00EFve\u201D \u2014 7?", header),
                sampleEvaluated("sms:2", "+919876543210", "Duplicate body", header),
                sampleEvaluated("sms:3", "+919876543210", "Duplicate body", header),
                sampleEvaluated("sms:4", "+919876543210", "naive", header),
                sampleEvaluated("sms:5", "+919876543210", "na\u00EFve", header),
                sampleEvaluated("sms:6", "+919876543210", longText, header),
                sampleEvaluated("mms:7", "+919876543210", "", header),
                sampleEvaluated("sms:8", "You", "> \"Duplicate body\"\nLatest duplicate", header),
                sampleEvaluated("sms:9", "You", "> \"Meet at \"naive\" - 7?\"\nTransliterated", header),
                sampleEvaluated("sms:10", "You", "> \"naive\"\nTransliterated duplicate", header),
                sampleEvaluated("sms:11", "You", "> \"$truncatedAscii\"\nASCII ellipsis", header),
                sampleEvaluated("sms:12", "You", "> \"$truncatedUnicode\"\nUnicode ellipsis", header),
                sampleEvaluated("sms:13", "You", "> \"attachment\"\nAttachment fallback", header),
                sampleEvaluated("sms:14", "You", "> \"Deleted outside slice\"\nMissing", header),
            )
        val mmsMeta = mapOf("mms:7" to createTestMmsMeta(mmsId = 7L, partId = 70L, filename = "photo.jpg"))
        val fallbacks = setOf("Attachment")
        val batchResolved = SmsInlineQuoteSupport.resolveQuotedOriginalMessageIds(messages, mmsMeta, fallbacks)

        val expectedById =
            mapOf(
                "sms:8" to "sms:3",
                "sms:9" to "sms:1",
                "sms:10" to "sms:5",
                "sms:11" to "sms:6",
                "sms:12" to "sms:6",
                "sms:13" to "mms:7",
                "sms:14" to null,
            )
        expectedById.forEach { (messageId, expectedTarget) ->
            val msg = messages.first { it.sms.messageId == messageId }
            val parsed = SmsInlineQuoteSupport.parseInlineQuotedMessage(msg.sms.body)!!
            val legacyTarget =
                SmsInlineQuoteSupport.findQuotedOriginalMessageId(
                    quotedText = parsed.quotedText,
                    currentMessageId = messageId,
                    messages = messages,
                    mmsMetaByMessageId = mmsMeta,
                    attachmentFallbackLabels = fallbacks,
                )
            assertEquals("Expected legacy parity for $messageId", expectedTarget, legacyTarget)
            assertEquals("Expected batch parity for $messageId", legacyTarget, batchResolved[messageId])
        }
        assertNull(batchResolved["sms:14"])
    }

    @Test
    fun resolveQuotedOriginalMessageIds_benchmarkOutperformsLegacyScanOn500MessageNonAsciiThread() {
        val header = TraiHeaderParser.parse("+919876543210")
        val messages =
            buildList(500) {
                for (index in 0 until 500) {
                    val body =
                        when {
                            index >= 460 && index % 2 == 0 ->
                                "> \"Deleted non-ASCII quote $index \u2014 \u0928\u092E\u0938\u094D\u0924\u0947\"\nReply $index"
                            index >= 460 -> {
                                val targetIdx = index - 400
                                "> \"Message $targetIdx: cafe naive - \u0928\u092E\u0938\u094D\u0924\u0947 \uD83D\uDE80\"\nReply $index"
                            }
                            else ->
                                "Message $index: caf\u00E9 na\u00EFve \u2014 \u0928\u092E\u0938\u094D\u0924\u0947 \uD83D\uDE80"
                        }
                    add(sampleEvaluated("sms:$index", "+919876543210", body, header))
                }
            }
        val quotedMessages =
            messages.mapNotNull { msg ->
                SmsInlineQuoteSupport.parseInlineQuotedMessage(msg.sms.body)?.let { msg.sms.messageId to it.quotedText }
            }

        // Warmup
        SmsInlineQuoteSupport.resolveQuotedOriginalMessageIds(messages, emptyMap())

        val legacyStartNs = System.nanoTime()
        val legacyResolved =
            buildMap {
                quotedMessages.forEach { (id, quotedText) ->
                    SmsInlineQuoteSupport
                        .findQuotedOriginalMessageId(quotedText, id, messages, emptyMap())
                        ?.let { put(id, it) }
                }
            }
        val legacyElapsedNs = System.nanoTime() - legacyStartNs

        val batchStartNs = System.nanoTime()
        val batchResolved = SmsInlineQuoteSupport.resolveQuotedOriginalMessageIds(messages, emptyMap())
        val batchLookupResults =
            buildMap {
                quotedMessages.forEach { (id, _) -> batchResolved[id]?.let { put(id, it) } }
            }
        val batchElapsedNs = System.nanoTime() - batchStartNs

        assertEquals(legacyResolved, batchLookupResults)
        assertTrue(
            "Expected batch resolver (${batchElapsedNs / 1_000_000.0}ms) to be faster than legacy scan " +
                "(${legacyElapsedNs / 1_000_000.0}ms)",
            batchElapsedNs < legacyElapsedNs,
        )
    }

    @Test
    fun swipeToReplyBubbleContainer_doesNotRecomposeBubbleContentDuringDragFrames() {
        var contentRecompositionCount = 0
        var swipeReplyTriggerCount = 0

        composeRule.setContent {
            MySmsTheme {
                SwipeToReplyBubbleContainer(
                    messageId = "sms:perf-1",
                    isOutbound = false,
                    enabled = true,
                    onSwipeReply = { swipeReplyTriggerCount++ },
                ) {
                    contentRecompositionCount++
                    Box(modifier = Modifier.width(320.dp).height(64.dp).testTag("swipe_perf_bubble"))
                }
            }
        }
        composeRule.waitForIdle()
        val baselineRecompositions = contentRecompositionCount

        // Drag right in multiple frames crossing both 0.05f indicator gate and 1.0f reply threshold, then release.
        composeRule.onNodeWithTag("swipe_perf_bubble").performTouchInput {
            down(Offset(20f, 32f))
            for (step in 1..12) {
                advanceEventTime(16L)
                moveTo(Offset(20f + step * 20f, 32f))
            }
            advanceEventTime(16L)
            up()
        }
        composeRule.waitForIdle()

        assertEquals(1, swipeReplyTriggerCount)
        assertEquals(baselineRecompositions, contentRecompositionCount)

        // Rapid short drag followed by cancel must not trigger reply or recompose bubble content.
        composeRule.onNodeWithTag("swipe_perf_bubble").performTouchInput {
            down(Offset(20f, 32f))
            for (step in 1..4) {
                advanceEventTime(16L)
                moveTo(Offset(20f + step * 10f, 32f))
            }
            cancel()
        }
        composeRule.waitForIdle()

        assertEquals(1, swipeReplyTriggerCount)
        assertEquals(baselineRecompositions, contentRecompositionCount)
    }

    private fun findCustomAction(
        testTag: String,
        label: String,
    ) = composeRule
        .onNodeWithTag(testTag)
        .fetchSemanticsNode()
        .config[SemanticsActions.CustomActions]
        .firstOrNull { it.label == label }
}

private fun sampleEvaluated(
    messageId: String,
    sender: String,
    body: String,
    header: com.mysmsapp.privatesms.core.model.TraiHeaderInfo,
): EvaluatedSmsMessage =
    EvaluatedSmsMessage(
        sms =
            IncomingSms(
                messageId = messageId,
                sender = sender,
                body = body,
                timestampEpochMs = 1_765_000_000_000L,
                formattedTime = "10:15 AM",
            ),
        decision =
            ClassificationDecision(
                messageId = messageId,
                category = SmsCategory.PERSONAL,
                customFolderName = null,
                labels = emptySet(),
                transactionScore = 0.0,
                promotionScore = 0.0,
                confidence = 0.95,
                traiHeader = header,
                phishingBanner = null,
                normalizedTemplateHash = "hash-$messageId",
                winningRuleId = "rule_personal",
                rulePackVersion = "1.0.0",
                whyIsThisHere =
                    WhyIsThisHereInfo(
                        traiSuffix = header.suffix,
                        traiSignalSummary = "Personal sender",
                        traiPriorWeight = 0.0,
                        winningRuleId = "rule_personal",
                        winningSignalSummary = "Personal conversation",
                        compactCardSummary = "Personal",
                        passbookNote = "",
                    ),
            ),
        financialTransaction = null,
    )

private fun createTestMmsMeta(
    mmsId: Long,
    partId: Long,
    filename: String,
): MmsMessageMeta =
    MmsMessageMeta(
        mmsId = mmsId,
        downloadState = MmsDownloadState.DOWNLOADED,
        parts =
            listOf(
                ThreadMmsPart(
                    partId = partId,
                    partUri = Uri.parse("content://mms/part/$partId"),
                    contentType = "image/jpeg",
                    filename = filename,
                ),
            ),
    )

private fun createSingleInboundThreadRepo(
    threadId: Long,
    body: String,
): FakeInMemoryTelephonyThreadRepository =
    FakeInMemoryTelephonyThreadRepository(
        initialRecords =
            listOf(
                ThreadSmsRecord(
                    providerId = 1L,
                    threadId = threadId,
                    address = "+919876543210",
                    body = body,
                    timestampEpochMs = 1_765_000_000_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                ),
            ),
        resolvedThreadId = threadId,
    )

private fun createRecordingCustodyHandler(
    context: Context,
    onSendText: (String) -> Unit,
): OutboundSmsCustodyHandler =
    OutboundSmsCustodyHandler(
        context = context,
        smsTransportGateway =
            object : SmsTransportGateway {
                override fun sendTextSms(
                    subId: Int,
                    destinationAddress: String,
                    body: String,
                    sentIntent: PendingIntent?,
                ) {
                    onSendText(body)
                }

                override fun downloadMultimediaMessage(
                    subId: Int,
                    contentLocation: String,
                    destinationContentUri: Uri,
                    downloadedIntent: PendingIntent?,
                ) = Unit
            },
        notificationDispatcher = noOpNotificationDispatcher(),
        providerStore = TelephonySmsProviderStore(context, noOpInboxSorter()),
        smsRoleController = createHeldSmsRoleController(context),
    )

private fun createFailingMmsCoordinator(mmsRequests: MutableList<OutboundMmsRequest>): MmsTransportCoordinator =
    object : MmsTransportCoordinator {
        override val transferStates: StateFlow<Map<String, MmsTransferState>> = MutableStateFlow(emptyMap())

        override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
            mmsRequests.add(request)
            return MmsSubmissionResult.Rejected(MmsErrorMapper.groupMmsUnsupported())
        }

        override fun handleInboundWapPush(
            rawPduBytes: ByteArray,
            subscriptionId: Int,
            autoDownload: Boolean,
        ): InboundWapPushOutcome = error("Not used")

        override fun retryDownloadNotification(
            notificationMmsId: Long,
            contentLocation: String,
            transactionId: String,
            subscriptionId: Int,
        ): MmsSubmissionResult = error("Not used")

        override fun retryFailedOutboundMms(
            mmsId: Long,
            subscriptionIdOverride: Int?,
        ): MmsSubmissionResult = error("Not used")

        override fun onPendingIntentResult(
            transferId: String,
            resultCode: Int,
            responseData: ByteArray?,
            httpStatusCode: Int,
        ) = Unit
    }

private fun noOpNotificationDispatcher(): SmsNotificationDispatcher =
    object : SmsNotificationDispatcher {
        override fun ensureChannelsRegistered() = Unit

        override fun notifyIncomingSms(
            messageUri: Uri?,
            sender: String,
            body: String,
            subId: Int,
            threadId: Long?,
        ) = Unit

        override fun notifyIncomingMms(
            mmsUri: Uri?,
            sender: String?,
            subject: String?,
            retryableDownloadPending: Boolean,
            subId: Int,
            threadId: Long?,
        ) = Unit

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
        ) = Unit
    }

private suspend fun withScheduledQuoteViewModel(
    threadId: Long,
    body: String,
    shouldFail: () -> Boolean = { false },
    block: suspend (LiveConversationViewModel, PrivateSmsDatabase) -> Unit,
) {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val database = PrivateSmsDatabase.buildInMemoryForTest(context)
    try {
        val viewModel =
            LiveConversationViewModel(
                scopedInboxRepository = ScopedInboxRepository(database, ioDispatcher = Dispatchers.Unconfined),
                telephonyThreadRepository = createSingleInboundThreadRepo(threadId = threadId, body = body),
                outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                scheduledSmsRadioDispatcher = createTestScheduledDispatcher(context, database, shouldFail),
                ioDispatcher = Dispatchers.Unconfined,
                draftSaveDebounceMs = 0L,
            )
        viewModel.bindConversation(senderAddress = "+919876543210", threadId = threadId)
        block(viewModel, database)
    } finally {
        database.close()
    }
}

private fun LiveConversationViewModel.confirmScheduleReply(nowMs: Long) {
    onOpenScheduleSheet(nowEpochMillis = nowMs)
    onConfirmScheduleReply(nowEpochMillis = nowMs)
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
}

private suspend fun PrivateSmsDatabase.allScheduledMessages() =
    scheduledMessageLedgerDao()
        .observeAllWithParts()
        .first()
        .map { it.message }

private fun noOpInboxSorter(): BackgroundInboxSorter =
    object : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
    }

private fun createTestScheduledDispatcher(
    context: Context,
    database: PrivateSmsDatabase,
    shouldFail: () -> Boolean,
): ScheduledSmsRadioDispatcher {
    val directBootIndexStore = createTestDirectBootTriggerIndexStore(context)
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    val exactAlarmCapability =
        object : ExactAlarmCapability {
            override fun canScheduleExactAlarms(): Boolean = true

            override fun createRequestExactAlarmIntent(): Intent = Intent()
        }
    val notificationHelper =
        ScheduleNotificationHelper::class.java.constructors
            .first { it.parameterCount == 2 && it.parameterTypes[1].name.endsWith("VaultAuthSessionManager") }
            .newInstance(context, null) as ScheduleNotificationHelper
    val smsRoleController = createHeldSmsRoleController(context)
    val smsRadioTransport =
        object : SmsRadioTransport {
            override fun sendSinglePart(
                subId: Int?,
                recipientAddress: String,
                text: String,
                sentIntent: PendingIntent,
            ) = Unit

            override fun sendMultipart(
                subId: Int?,
                recipientAddress: String,
                parts: List<String>,
                sentIntents: List<PendingIntent>,
            ) = Unit
        }
    val ledgerProvider =
        Provider<ScheduledMessageLedgerDao> {
            if (shouldFail()) error("Simulated schedule failure")
            database.scheduledMessageLedgerDao()
        }
    lateinit var coordinator: DirectBootScheduleCoordinator
    val dispatcherCtor = ScheduledSmsRadioDispatcher::class.java.constructors.first { it.parameterCount == 17 }
    val dispatcher =
        dispatcherCtor.newInstance(
            context,
            ledgerProvider,
            directBootIndexStore,
            notificationHelper,
            exactAlarmCapability,
            smsRadioTransport,
            TelephonySmsProviderStore(context, noOpInboxSorter()),
            smsRoleController,
            Provider { coordinator },
            Dispatchers.Unconfined,
            TelephonyMetadataPreferenceReader.defaultDisabled(),
            EmptyActiveSimProvider,
            null,
            null,
            null,
            null,
            null,
        ) as ScheduledSmsRadioDispatcher
    coordinator =
        createTestScheduleCoordinator(
            context = context,
            directBootIndexStore = directBootIndexStore,
            notificationHelper = notificationHelper,
            exactAlarmCapability = exactAlarmCapability,
            database = database,
            dispatcher = dispatcher,
        )
    return dispatcher
}

private fun createTestDirectBootTriggerIndexStore(context: Context): Any {
    val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    val providerInterface = Class.forName("com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider")
    val wrappingKeyProvider =
        Proxy.newProxyInstance(providerInterface.classLoader, arrayOf(providerInterface)) { _, _, _ ->
            wrappingKey
        }
    val storeClass = Class.forName("com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore")
    return storeClass.getConstructor(Context::class.java, providerInterface).newInstance(context, wrappingKeyProvider)
}

@Suppress("LongParameterList")
private fun createTestScheduleCoordinator(
    context: Context,
    directBootIndexStore: Any,
    notificationHelper: ScheduleNotificationHelper,
    exactAlarmCapability: ExactAlarmCapability,
    database: PrivateSmsDatabase,
    dispatcher: ScheduledSmsRadioDispatcher,
): DirectBootScheduleCoordinator {
    val coordinatorCtor = DirectBootScheduleCoordinator::class.java.constructors.first { it.parameterCount == 11 }
    val userUnlockedChecker =
        object : UserUnlockedChecker {
            override fun isUserUnlocked(): Boolean = true
        }
    val fallbackWorkScheduler =
        object : FallbackWorkScheduler {
            override fun scheduleInexactFallbackWork(
                uniqueKey: String,
                delayMillis: Long,
            ) = Unit

            override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
        }
    return coordinatorCtor.newInstance(
        context,
        directBootIndexStore,
        notificationHelper,
        exactAlarmCapability,
        userUnlockedChecker,
        fallbackWorkScheduler,
        Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
        Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
        Provider { dispatcher },
        Dispatchers.Unconfined,
        { ZoneId.systemDefault() },
    ) as DirectBootScheduleCoordinator
}

private fun createHeldSmsRoleController(context: Context): SmsRoleController =
    object : SmsRoleController {
        override val packageName: String = context.packageName
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }
