package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import android.provider.Telephony
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.SmsDeliveryReportStatus
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneOffset
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveAl3InboxParityTest {
    @get:Rule(order = 0)
    val registerComposeActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val appContext = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = appContext.packageName
                    }
                shadowOf(appContext.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: ScopedInboxRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = ScopedInboxRepository(database = db, ioDispatcher = Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `LiveConversationViewModel onAddAttachments stages multiple URIs in a batch and deduplicates`() {
        val uri1 = Uri.parse("content://media/external/images/media/1")
        val uri2 = Uri.parse("content://media/external/images/media/2")
        val loader =
            object : MmsAttachmentUriLoader {
                override fun inspectUri(uri: Uri): DraftMmsAttachment? =
                    when (uri) {
                        uri1 ->
                            DraftMmsAttachment(
                                uri = uri.toString(),
                                contentType = "image/jpeg",
                                displayName = "first.jpg",
                                sizeBytes = 2_000L,
                            )
                        uri2 ->
                            DraftMmsAttachment(
                                uri = uri.toString(),
                                contentType = "image/jpeg",
                                displayName = "second.jpg",
                                sizeBytes = 3_000L,
                            )
                        else -> null
                    }

                override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? {
                    val item = inspectUri(uri) ?: return null
                    return MmsAttachmentInput(
                        contentType = item.contentType,
                        bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()),
                        filename = item.displayName,
                    )
                }
            }
        val vm =
            LiveConversationViewModel(
                scopedInboxRepository = repository,
                telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(emptyList()),
                outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                mmsAttachmentUriLoader = loader,
                mmsAttachmentPreparer = MmsAttachmentPreparer(),
                mmsCarrierConfigResolver =
                    object : MmsCarrierConfigResolver {
                        override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                            MmsCarrierConfig(
                                subscriptionId = subscriptionId,
                                maxMessageSizeBytes = 300 * 1024,
                            )
                    },
                ioDispatcher = Dispatchers.Unconfined,
                draftSaveDebounceMs = 0L,
            )

        vm.onAddAttachments(listOf(uri1, uri2, uri1))
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.pendingAttachments.size == 2 && vm.uiState.value.mmsBudget != null
        }

        assertEquals(
            listOf("first.jpg", "second.jpg"),
            vm.uiState.value.pendingAttachments
                .map { it.displayName },
        )
    }

    @Test
    fun `ConversationAttachPickerMenu renders Contact item with 48dp touch target when wired`() {
        var contactClicked = 0
        composeRule.setContent {
            MySmsTheme {
                ConversationAttachPickerMenu(
                    expanded = true,
                    onDismissRequest = {},
                    onAttachVisualMediaClick = {},
                    onAttachContactClick = { contactClicked++ },
                    onAttachDocumentClick = {},
                    onFallbackAttachClick = {},
                )
            }
        }

        composeRule.onNodeWithTag("conversation_attach_menu_media").assertIsDisplayed()
        composeRule
            .onNodeWithTag("conversation_attach_menu_contact")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithTag("conversation_attach_menu_files").assertIsDisplayed()
        composeRule.onNodeWithText("Audio & files").assertIsDisplayed()
        assertEquals(1, contactClicked)
    }

    @Test
    fun `ContextualSmartReplyEngine generates up to 3 personal replies and suppresses non-personal threads`() {
        val personalQuestion =
            evaluatedMessage(
                id = "sms:1",
                sender = "+919820100101",
                body = "Are you on your way?",
                category = SmsCategory.PERSONAL,
            )
        val replies = ContextualSmartReplyEngine.resolveContextualSmartReplies(listOf(personalQuestion), emptyMap())
        assertTrue(replies.isNotEmpty())
        assertTrue(replies.size <= 3)
        assertTrue(replies.any { it.contains("way", ignoreCase = true) })

        // Suppressed when last message is outgoing
        val outboundMeta =
            mapOf(
                "sms:1" to
                    OutboundMessageMeta(
                        providerUri = "content://sms/1",
                        status = OutboundMessageStatus.SENT,
                    ),
            )
        assertTrue(ContextualSmartReplyEngine.resolveContextualSmartReplies(listOf(personalQuestion), outboundMeta).isEmpty())

        // Suppressed for OTP
        val otpMessage =
            evaluatedMessage(
                id = "sms:2",
                sender = "+919820100101",
                body = "Your OTP is 482910. Valid for 10 minutes.",
                category = SmsCategory.PERSONAL,
                labels = setOf(MessageLabel.OTP),
            )
        assertTrue(ContextualSmartReplyEngine.resolveContextualSmartReplies(listOf(otpMessage), emptyMap()).isEmpty())

        // Suppressed for Promotional
        val promoMessage =
            evaluatedMessage(
                id = "sms:3",
                sender = "+919820100101",
                body = "Flat 50% off sale ends tonight!",
                category = SmsCategory.PROMOTIONS,
            )
        assertTrue(ContextualSmartReplyEngine.resolveContextualSmartReplies(listOf(promoMessage), emptyMap()).isEmpty())

        // Suppressed for TRAI commercial header
        val traiMessage =
            evaluatedMessage(
                id = "sms:4",
                sender = "AX-HDFCBK-S",
                body = "Thank you for banking with us.",
                category = SmsCategory.PERSONAL,
            )
        assertTrue(ContextualSmartReplyEngine.resolveContextualSmartReplies(listOf(traiMessage), emptyMap()).isEmpty())

        // Optional smartReplyProvider overrides fallback when eligible
        val customReplies =
            ContextualSmartReplyEngine.resolveContextualSmartReplies(
                messages = listOf(personalQuestion),
                outboundMetaByMessageId = emptyMap(),
                smartReplyProvider = { listOf("Yes!", "5 mins", "See you soon", "Extra 4th ignored") },
            )
        assertEquals(listOf("Yes!", "5 mins", "See you soon"), customReplies)
    }

    @Test
    fun `ConversationMoveRuleScreen shows contextual smart replies on empty draft, hides on typing, and inserts tapped reply`() {
        val personalMessage =
            evaluatedMessage(
                id = "sms:10",
                sender = "+919820100101",
                body = "Thanks for sending the notes!",
                category = SmsCategory.PERSONAL,
            )
        var draftState by mutableStateOf("")

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        sampleUiState(
                            messages = listOf(personalMessage),
                            replyDraft = draftState,
                        ),
                    onReplyDraftChanged = { draftState = it },
                )
            }
        }

        // Smart reply strip visible when draft is empty
        composeRule.onNodeWithTag("conversation_smart_reply_strip").assertIsDisplayed()
        composeRule
            .onNodeWithTag("conversation_smart_reply_chip_0")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Tap first smart reply -> inserts into draft and hides strip
        composeRule.onNodeWithTag("conversation_smart_reply_chip_0").performClick()
        composeRule.waitForIdle()
        assertEquals("You're welcome!", draftState)
        composeRule.onAllNodesWithTag("conversation_smart_reply_strip").assertCountEquals(0)
    }

    @Test
    fun `MessageDetailsFormatter and sheet show timestamp, SIM, status, MMS size, and hide unavailable fields`() {
        val utcConfig = MessageDetailsFormatConfig(zoneId = ZoneOffset.UTC, locale = Locale.US)
        val details = buildSampleOutboundMmsDetails(utcConfig)
        assertEquals("MMS", details.messageTypeLabel)
        assertEquals("To", details.directionAddressLabel)
        assertEquals("+919820100101", details.addressValue)
        assertNotNull(details.formattedTimestamp)
        assertTrue(Regex(":\\d{2}\\s[AP]M").containsMatchIn(details.formattedTimestamp!!))
        assertEquals("SIM 1 · Jio", details.simLabel)
        assertEquals("Delivered", details.deliveryStatusLabel)
        assertEquals("150.0 KB", details.payloadSizeLabel)

        val inboundDetails =
            MessageDetailsFormatter.build(
                item = evaluatedMessage(id = "sms:88", sender = "+919820100101", body = "Hello"),
                metadata = MessageDetailsMetadata(fallbackAddress = "+919820100101"),
                formatConfig = utcConfig,
            )
        assertEquals("SMS", inboundDetails.messageTypeLabel)
        assertEquals("From", inboundDetails.directionAddressLabel)
        assertNull(inboundDetails.simLabel)
        assertNull(inboundDetails.deliveryStatusLabel)
        assertNull(inboundDetails.payloadSizeLabel)

        composeRule.setContent {
            MySmsTheme { MessageDetailsBottomSheetContent(details = details) }
        }
        composeRule.onNodeWithTag("message_details_sheet_content").assertIsDisplayed()
        composeRule.onNodeWithText("MMS").assertIsDisplayed()
        composeRule.onNodeWithText("SIM 1 · Jio").assertIsDisplayed()
        composeRule.onNodeWithText("Delivered").assertIsDisplayed()
        composeRule.onNodeWithText("150.0 KB").assertIsDisplayed()
    }

    private fun buildSampleOutboundMmsDetails(formatConfig: MessageDetailsFormatConfig): MessageDetailsUiModel =
        MessageDetailsFormatter.build(
            item = evaluatedMessage(id = "mms:77", sender = "You", body = "Vacation photo"),
            metadata =
                MessageDetailsMetadata(
                    outboundMeta =
                        OutboundMessageMeta(
                            providerUri = "content://mms/77",
                            status = OutboundMessageStatus.SENT,
                            simLabel = "SIM 1 · Jio",
                            deliveryReportStatus = SmsDeliveryReportStatus.DELIVERED,
                        ),
                    mmsMeta = MmsMessageMeta(mmsId = 77L, messageSizeBytes = 153_600L, simLabel = "SIM 1 · Jio"),
                    fallbackAddress = "+919820100101",
                ),
            formatConfig = formatConfig,
        )

    @Test
    fun `LiveConversationViewModel preserves inbound SIM metadata and opens MESSAGE_DETAILS sheet`() {
        val inboundRecord =
            ThreadSmsRecord(
                providerId = 501L,
                threadId = 42L,
                address = "+919820100101",
                body = "Checking SIM label preservation",
                timestampEpochMs = 1_764_920_045_000L,
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                subId = 2,
                isRead = true,
            )
        val fakeTelephony = FakeInMemoryTelephonyThreadRepository(listOf(inboundRecord), resolvedThreadId = 42L)
        val activeSimProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = true

                override fun getActiveSims(): List<ActiveSimSlot> =
                    listOf(
                        ActiveSimSlot(
                            subscriptionId = 2,
                            simSlotIndex = 1,
                            displayName = "Airtel",
                            carrierName = "Airtel",
                            isDefaultSms = true,
                        ),
                    )

                override fun getDefaultSmsSubscriptionId(): Int = 2
            }
        val vm =
            LiveConversationViewModel(
                scopedInboxRepository = repository,
                telephonyThreadRepository = fakeTelephony,
                outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                activeSimProvider = activeSimProvider,
                ioDispatcher = Dispatchers.Unconfined,
                draftSaveDebounceMs = 0L,
            )

        vm.bindConversation(senderAddress = "+919820100101", threadId = 42L)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.messages.size == 1
        }

        val messageId =
            vm.uiState.value.messages
                .single()
                .sms.messageId
        assertEquals(2, vm.uiState.value.messageSubIdByMessageId[messageId])
        assertTrue(
            vm.uiState.value.messageSimLabelByMessageId[messageId]
                ?.startsWith("SIM 2") == true,
        )

        vm.openMessageDetails(messageId)
        assertEquals(ActiveSheetMode.MESSAGE_DETAILS, vm.uiState.value.activeSheetMode)
        assertEquals(messageId, vm.uiState.value.selectedMessageId)
    }

    @Test
    fun `ConversationMoveRuleScreen shows Info button and MessageActionsBottomSheetContent shows details row`() {
        var infoClicks = 0
        var sheetMode by mutableStateOf(ActiveSheetMode.MESSAGE_ACTION_BAR)
        val sampleMessage =
            evaluatedMessage(
                id = "sms:12",
                sender = "+919820100101",
                body = "Info button test",
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        sampleUiState(
                            messages = listOf(sampleMessage),
                            selectedMessageId = "sms:12",
                            activeSheetMode = sheetMode,
                        ),
                    onOpenMessageDetails = { infoClicks++ },
                )
            }
        }

        composeRule
            .onNodeWithTag("message_action_overflow")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("message_action_info")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, infoClicks)

        sheetMode = ActiveSheetMode.MESSAGE_ACTIONS
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("message_action_details")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(2, infoClicks)
    }

    @Test
    fun `Thread Gallery loads full thread on demand, renders Media Links Files tabs, and triggers Show in chat`() {
        val fakeTelephony = FakeInMemoryTelephonyThreadRepository(sampleGalleryRecords(), resolvedThreadId = 99L)
        val vm = createTestLiveConversationViewModel(context, repository, fakeTelephony)
        vm.bindConversation(senderAddress = "+919820100101", threadId = 99L)
        composeRule.waitUntil(timeoutMillis = 3_000L) { vm.uiState.value.messages.size == 2 }

        vm.openThreadGallery()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.isThreadGalleryOpen && !vm.uiState.value.isThreadGalleryLoading
        }
        val gallery = vm.uiState.value.threadGalleryContent
        assertEquals(1, gallery.media.size)
        assertEquals(1, gallery.links.size)
        assertEquals(1, gallery.files.size)

        var jumpedMessageId: String? = null
        composeRule.setContent {
            MySmsTheme {
                ConversationThreadGalleryDialog(
                    threadTitle = "Aarav",
                    isLoading = false,
                    content = gallery,
                    onDismiss = {},
                    onOpenPhoto = { _, _ -> },
                    onOpenMediaFile = {},
                    onOpenLink = {},
                    onShowInChat = { jumpedMessageId = it },
                )
            }
        }

        composeRule.onNodeWithTag("thread_gallery_media_grid").assertIsDisplayed()
        composeRule.onNodeWithTag("thread_gallery_media_item_0").assertIsDisplayed()

        composeRule.onNodeWithTag("thread_gallery_tab_links").performClick()
        composeRule.onNodeWithTag("thread_gallery_links_list").assertIsDisplayed()
        composeRule.onNodeWithTag("thread_gallery_link_show_in_chat_0").performClick()
        assertEquals("sms:1", jumpedMessageId)

        composeRule.onNodeWithTag("thread_gallery_tab_files").performClick()
        composeRule.onNodeWithTag("thread_gallery_files_list").assertIsDisplayed()
        composeRule.onNodeWithText("invoice.pdf").assertIsDisplayed()
    }

    private fun sampleGalleryRecords(): List<ThreadSmsRecord> =
        listOf(
            ThreadSmsRecord(
                providerId = 1L,
                threadId = 99L,
                address = "+919820100101",
                body = "Check out https://example.com/guide",
                timestampEpochMs = 1_764_920_100_000L,
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                subId = 1,
                isRead = true,
            ),
            ThreadSmsRecord(
                providerId = 2L,
                threadId = 99L,
                address = "+919820100101",
                body = "Invoice attached",
                timestampEpochMs = 1_764_920_200_000L,
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                subId = 1,
                isRead = true,
                isMms = true,
                mmsParts =
                    listOf(
                        ThreadMmsPart(
                            partId = 10L,
                            contentType = "image/jpeg",
                            partUri = Uri.parse("content://mms/part/10"),
                            filename = "trip.jpg",
                        ),
                        ThreadMmsPart(
                            partId = 11L,
                            contentType = "application/pdf",
                            partUri = Uri.parse("content://mms/part/11"),
                            filename = "invoice.pdf",
                        ),
                    ),
            ),
        )

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `MmsPhotoViewerDialog pages across multiple photos with counter liveRegion, Prev Next buttons, and keyboard arrows`() {
        val parts =
            listOf(
                ThreadMmsPart(
                    partId = 1L,
                    contentType = "image/jpeg",
                    partUri = Uri.parse("content://mms/part/1"),
                    filename = "first.jpg",
                ),
                ThreadMmsPart(
                    partId = 2L,
                    contentType = "image/jpeg",
                    partUri = Uri.parse("content://mms/part/2"),
                    filename = "second.jpg",
                ),
            )
        val sharedParts = mutableListOf<String>()

        composeRule.setContent {
            MySmsTheme {
                MmsPhotoViewerDialog(
                    parts = parts,
                    initialIndex = 0,
                    onDismiss = {},
                    onShareClick = { sharedParts += it.filename.orEmpty() },
                )
            }
        }

        // Counter shows 1 / 2 with polite live region
        composeRule
            .onNodeWithTag("mms_photo_viewer_counter")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithText("1 / 2").assertIsDisplayed()

        // Prev disabled on first photo, Next enabled and >=48dp
        composeRule
            .onNodeWithTag("mms_photo_viewer_prev")
            .assertIsNotEnabled()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("mms_photo_viewer_next")
            .assertIsEnabled()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag("mms_photo_viewer_counter").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("2 / 2").assertIsDisplayed()
        composeRule.onNodeWithTag("mms_photo_viewer_next").assertIsNotEnabled()
        composeRule.onNodeWithTag("mms_photo_viewer_prev").assertIsEnabled()

        // Share acts on active photo (second.jpg)
        composeRule.onNodeWithTag("mms_photo_viewer_share").performClick()
        assertEquals(listOf("second.jpg"), sharedParts)

        // Left arrow key returns to page 1 when not zoomed
        composeRule.onNodeWithTag("mms_photo_viewer_pager").performKeyInput {
            pressKey(Key.DirectionLeft)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1 / 2").assertIsDisplayed()
    }

    private fun sampleUiState(
        messages: List<EvaluatedSmsMessage>,
        replyDraft: String = "",
        selectedMessageId: String? = null,
        activeSheetMode: ActiveSheetMode = ActiveSheetMode.NONE,
    ): ConversationMoveUiState =
        ConversationMoveUiState(
            threadHeader = TraiHeaderParser.parse("+919820100101"),
            messages = messages,
            selectedMessageId = selectedMessageId,
            activeSheetMode = activeSheetMode,
            replyDraft = replyDraft,
            contactDisplayName = "Aarav",
        )

    private fun evaluatedMessage(
        id: String,
        sender: String,
        body: String,
        category: SmsCategory = SmsCategory.PERSONAL,
        labels: Set<MessageLabel> = emptySet(),
    ): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse(sender)
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = sender,
                    body = body,
                    timestampEpochMs = 1_764_920_045_000L,
                ),
            decision =
                ClassificationDecision(
                    messageId = id,
                    category = category,
                    labels = labels,
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 1.0,
                    traiHeader = header,
                    normalizedTemplateHash = "hash-$id",
                    winningRuleId = "test-rule",
                    rulePackVersion = "1.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Test",
                            traiPriorWeight = 0.0,
                            winningRuleId = "test-rule",
                            winningSignalSummary = "Test",
                            compactCardSummary = "Test",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )
    }
}
