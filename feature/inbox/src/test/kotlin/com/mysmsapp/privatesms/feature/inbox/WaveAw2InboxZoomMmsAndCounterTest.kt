package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveAw2InboxZoomMmsAndCounterTest {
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

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedInboxRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedInboxRepository = ScopedInboxRepository(database = db, ioDispatcher = Dispatchers.Unconfined)
        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun sanitizeChatFontScale_clampsRangeAndGuardsNonFiniteValues() {
        assertEquals(0.85f, sanitizeChatFontScale(0.2f), 0.0001f)
        assertEquals(1.6f, sanitizeChatFontScale(2.5f), 0.0001f)
        assertEquals(1.25f, sanitizeChatFontScale(1.25f), 0.0001f)
        assertEquals(1.0f, sanitizeChatFontScale(Float.NaN), 0.0001f)
        assertEquals(1.0f, sanitizeChatFontScale(Float.POSITIVE_INFINITY), 0.0001f)
        assertEquals(1.0f, sanitizeChatFontScale(Float.NEGATIVE_INFINITY), 0.0001f)
    }

    @Test
    fun conversationScreen_rendersReadableBubblesAndFootersAtMaxChatScaleAnd2xSystemFontScale() {
        val header = TraiHeaderParser.parse("+919876543210")
        val incoming = sampleEvaluatedMessage("m1", "+919876543210", "Checking readability at max scale")
        val outbound = sampleEvaluatedMessage("m2", "+919876543210", "Looks clear and readable")

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    ConversationMoveRuleScreen(
                        state =
                            ConversationMoveUiState(
                                threadHeader = header,
                                messages = listOf(incoming, outbound),
                                selectedMessageId = null,
                                activeSheetMode = ActiveSheetMode.NONE,
                                outboundMetaByMessageId =
                                    mapOf(
                                        "m2" to
                                            OutboundMessageMeta(
                                                providerUri = "content://sms/2",
                                                status = OutboundMessageStatus.SENT,
                                                simLabel = "SIM 1",
                                            ),
                                    ),
                            ),
                        chatFontScale = 1.6f,
                        pinchToZoomEnabled = false,
                    )
                }
            }
        }

        composeRule.onNodeWithText("Checking readability at max scale").assertIsDisplayed()
        composeRule.onNodeWithText("Looks clear and readable").assertIsDisplayed()
        composeRule.onNodeWithText("10:15 AM · SIM 1 · Sent").assertIsDisplayed()
    }

    @Test
    fun conversationScreen_replyBarAndScheduleSheetShowRemainingCharsWithSimpleCharacters() {
        val header = TraiHeaderParser.parse("+919876543210")
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = header,
                            messages = listOf(sampleEvaluatedMessage("m1", "+919876543210", "Hi")),
                            selectedMessageId = null,
                            activeSheetMode = ActiveSheetMode.NONE,
                            replyDraft = "\u201CHello\u201D",
                            simpleCharactersEnabled = true,
                            showScheduleSheet = true,
                        ),
                )
            }
        }

        composeRule
            .onNodeWithTag("conversation_segment_counter")
            .assertIsDisplayed()
            .assertTextContains("7 chars · 153 left · 1 SMS (Standard)")
        composeRule
            .onAllNodesWithText("7 chars · 153 left · 1 SMS (Standard)", substring = true)
            .assertCountEquals(2)
    }

    @Test
    fun liveConversationViewModel_abortsMmsReplyOnUnreadableAttachmentWithSanitizedError() {
        var coordinatorCalls = 0
        val coordinator =
            object : MmsTransportCoordinator {
                override val transferStates: StateFlow<Map<String, MmsTransferState>> =
                    MutableStateFlow(emptyMap())

                override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
                    coordinatorCalls += 1
                    return MmsSubmissionResult.InFlight(
                        transferId = "tx-1",
                        mmsId = 1L,
                        stagedContentUri = Uri.parse("content://mms/staged/1"),
                        slotId = "slot-1",
                    )
                }

                override fun handleInboundWapPush(
                    rawPduBytes: ByteArray,
                    subscriptionId: Int,
                    autoDownload: Boolean,
                ): InboundWapPushOutcome = error("Not used in test")

                override fun retryDownloadNotification(
                    notificationMmsId: Long,
                    contentLocation: String,
                    transactionId: String,
                    subscriptionId: Int,
                ): MmsSubmissionResult = error("Not used in test")

                override fun retryFailedOutboundMms(
                    mmsId: Long,
                    subscriptionIdOverride: Int?,
                ): MmsSubmissionResult = error("Not used in test")

                override fun onPendingIntentResult(
                    transferId: String,
                    resultCode: Int,
                    responseData: ByteArray?,
                    httpStatusCode: Int,
                ) = Unit
            }
        val loader =
            object : MmsAttachmentUriLoader {
                override fun inspectUri(uri: Uri): DraftMmsAttachment =
                    DraftMmsAttachment(
                        uri = uri.toString(),
                        displayName = "receipt.jpg",
                        contentType = "image/jpeg",
                        sizeBytes = 1024L,
                    )

                override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? = null
            }

        val viewModel =
            LiveConversationViewModel(
                scopedInboxRepository = scopedInboxRepository,
                offlinePassbookRepository = offlinePassbookRepository,
                telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(emptyList(), resolvedThreadId = 10L),
                outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                mmsTransportCoordinator = coordinator,
                mmsAttachmentUriLoader = loader,
                appMetadataDao = db.appMetadataDao(),
                ioDispatcher = Dispatchers.Unconfined,
                draftSaveDebounceMs = 0L,
            )

        viewModel.bindConversation("+919876543210", threadId = 10L)
        viewModel.onReplyDraftChanged("Here is the receipt")
        viewModel.onAddAttachments(listOf(Uri.parse("content://com.example.private/docs/receipt.jpg")))
        viewModel.onSendReply()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, coordinatorCalls)
        assertEquals("Here is the receipt", viewModel.replyDraftState.value.draft)
        assertEquals(1, viewModel.uiState.value.pendingAttachments.size)
        assertTrue(viewModel.uiState.value.canRetryReplySend)
        val status =
            viewModel.uiState.value.mmsStatusMessage
                .orEmpty()
        assertTrue(status.contains("receipt.jpg"))
        assertFalse(status.contains("content://"))
    }

    private fun sampleEvaluatedMessage(
        id: String,
        sender: String,
        body: String,
    ): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse(sender)
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = sender,
                    body = body,
                    timestampEpochMs = 1_700_000_000_000L,
                    formattedTime = "10:15 AM",
                    isSavedContact = true,
                ),
            decision =
                ClassificationDecision(
                    messageId = id,
                    category = SmsCategory.PERSONAL,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 1.0,
                    traiHeader = header,
                    normalizedTemplateHash = "hash-$id",
                    winningRuleId = "rule-personal",
                    rulePackVersion = "1.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Personal contact",
                            traiPriorWeight = 0.0,
                            winningRuleId = "rule-personal",
                            winningSignalSummary = "Personal contact",
                            compactCardSummary = "Personal contact",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )
    }
}
