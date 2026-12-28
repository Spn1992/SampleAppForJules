package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.net.Uri
import android.provider.Telephony
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftBudgetState
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class MmsConversationViewModelAndUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedInboxRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedInboxRepository =
            ScopedInboxRepository(
                database = db,
                ioDispatcher = Dispatchers.Unconfined,
            )
        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `LiveConversationViewModel dispatches MMS reply via MmsTransportCoordinator and retries failed download`() {
        val fakeCoordinator = RecordingMmsTransportCoordinator()
        val vm = createMmsReplyTestViewModel(fakeCoordinator)

        vm.bindConversation(senderAddress = "+919876543210", threadId = 42L)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.mmsMetaByMessageId
                .containsKey("mms:77")
        }

        // 1. Retry failed MMS download & observe live transfer state transitions
        vm.onRetryMmsDownload(77L)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            fakeCoordinator.retriedNotifications.size == 1
        }
        assertEquals(77L, fakeCoordinator.retriedNotifications.single().first)
        assertEquals(
            MmsDownloadState.DOWNLOADING,
            vm.uiState.value.mmsMetaByMessageId["mms:77"]
                ?.downloadState,
        )

        val mappedError = MmsErrorMapper.mapSmsManagerError(android.telephony.SmsManager.MMS_ERROR_DATA_DISABLED)
        fakeCoordinator.transferStates.value =
            mapOf(
                "tx-dl-77" to MmsTransferState.Failed(mmsId = 77L, subscriptionId = 1, error = mappedError),
            )
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.mmsMetaByMessageId["mms:77"]
                ?.errorState == mappedError
        }
        assertEquals(
            MmsDownloadState.RETRYABLE_FAILURE,
            vm.uiState.value.mmsMetaByMessageId["mms:77"]
                ?.downloadState,
        )

        // 2. Attach photo, verify live MMS byte budget, and send MMS reply
        vm.onAddAttachment(Uri.parse("content://media/external/images/media/99"))
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.pendingAttachments.size == 1 && vm.uiState.value.mmsBudget != null
        }
        assertEquals(
            "1 KB / 300 KB · MMS",
            vm.uiState.value.mmsBudget
                ?.formatBudgetLabel(),
        )
        vm.onReplyDraftChanged("Sending my photo now")
        vm.onSendReply()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            fakeCoordinator.sentRequests.size == 1
        }
        val sent = fakeCoordinator.sentRequests.single()
        assertEquals(listOf("+919876543210"), sent.recipients)
        assertEquals("Sending my photo now", sent.textBody)
        assertEquals(1, sent.attachments.size)
        assertEquals("lunch_photo.jpg", sent.attachments.single().filename)
        assertTrue(
            vm.uiState.value.pendingAttachments
                .isEmpty(),
        )
    }

    @OptIn(ExperimentalRoborazziApi::class)
    @Test
    fun `ConversationMoveRuleScreen renders inline MMS media, failed download card, attachment strip, and captures PR screenshot`() {
        var retriedMmsId: Long? = null
        var attachClicked = false
        var removedUri: String? = null
        var sendClicked = false

        val evaluatedMessages =
            runBlocking {
                scopedInboxRepository.evaluateAndPersistBatch(
                    listOf(
                        IncomingSms(
                            messageId = "mms:10",
                            sender = "Priya Sharma",
                            body = "Here is the receipt from lunch today",
                            timestampEpochMs = 1_730_000_100_000L,
                            formattedTime = "2:14 PM",
                        ),
                        IncomingSms(
                            messageId = "mms:11",
                            sender = "Priya Sharma",
                            body = "",
                            timestampEpochMs = 1_730_000_160_000L,
                            formattedTime = "2:15 PM",
                        ),
                        IncomingSms(
                            messageId = "sms:12",
                            sender = "Priya Sharma",
                            body = "Got it, sending my photo now",
                            timestampEpochMs = 1_730_000_220_000L,
                            formattedTime = "2:16 PM",
                        ),
                    ),
                )
            }

        // Create real local PNG files so BitmapFactory.Options.inSampleSize decoding runs end-to-end
        val receiptFile =
            createSamplePng(File(context.cacheDir, "receipt_sample.png"), width = 320, height = 200, color = 0xFFD9C3A3.toInt())
        val parkFile = createSamplePng(File(context.cacheDir, "park_sample.png"), width = 160, height = 160, color = 0xFF7FA97B.toInt())

        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("Priya Sharma"),
                dateLabel = "Today",
                messages = evaluatedMessages,
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                outboundMetaByMessageId =
                    mapOf(
                        "sms:12" to
                            OutboundMessageMeta(
                                providerUri = "content://sms/12",
                                status = OutboundMessageStatus.SENT,
                                simLabel = "SIM 1",
                                subscriptionId = 1,
                            ),
                    ),
                mmsMetaByMessageId =
                    mapOf(
                        "mms:10" to
                            MmsMessageMeta(
                                mmsId = 10L,
                                parts =
                                    listOf(
                                        ThreadMmsPart(
                                            partId = 101L,
                                            partUri = Uri.fromFile(receiptFile),
                                            contentType = "image/png",
                                            filename = "receipt.png",
                                        ),
                                        ThreadMmsPart(
                                            partId = 102L,
                                            partUri = Uri.parse("content://mms/part/102"),
                                            contentType = "text/x-vcard",
                                            filename = "priya.vcf",
                                        ),
                                    ),
                                downloadState = MmsDownloadState.DOWNLOADED,
                            ),
                        "mms:11" to
                            MmsMessageMeta(
                                mmsId = 11L,
                                parts = emptyList(),
                                downloadState = MmsDownloadState.RETRYABLE_FAILURE,
                                contentLocation = "http://mms.carrier.local/dl/11",
                                transactionId = "TXN-11",
                                messageSizeBytes = 319_488L,
                                subscriptionId = 1,
                                simLabel = "SIM 1",
                            ),
                    ),
                pendingAttachments =
                    listOf(
                        DraftMmsAttachment(
                            uri = Uri.fromFile(parkFile).toString(),
                            contentType = "image/png",
                            displayName = "park_coffee.png",
                            sizeBytes = 143_360L,
                        ),
                        DraftMmsAttachment(
                            uri = "content://com.android.contacts/contacts/as_vcard/1",
                            contentType = "text/x-vcard",
                            displayName = "priya.vcf",
                            sizeBytes = 2_048L,
                        ),
                    ),
                mmsBudget =
                    MmsDraftBudgetState(
                        estimatedAttachmentsBytes = 145_408,
                        estimatedTotalBytes = 145_408,
                        maxMessageSizeBytes = 307_200,
                    ),
                availableSims =
                    listOf(
                        ActiveSimSlot(
                            subscriptionId = 1,
                            simSlotIndex = 0,
                            carrierName = "Airtel",
                            displayName = "Airtel",
                            isDefaultSms = true,
                        ),
                    ),
                selectedSubscriptionId = 1,
                hasReadPhoneStatePermission = true,
                isSmsRoleHeld = true,
            )

        composeRule.setContent {
            MySmsTheme {
                Box(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(844.dp),
                ) {
                    ConversationMoveRuleScreen(
                        state = state,
                        onRetryMmsDownload = { retriedMmsId = it },
                        onAttachClick = { attachClicked = true },
                        onRemoveAttachment = { removedUri = it },
                        onSendReply = { sendClicked = true },
                    )
                }
            }
        }

        Thread.sleep(150)
        composeRule.waitForIdle()

        // Verify Stitch-aligned elements
        composeRule.onNodeWithTag("mms_image_part_101", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("mms_attachment_chip_102", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Here is the receipt from lunch today").assertIsDisplayed()
        composeRule.onNodeWithText("MMS download incomplete").assertIsDisplayed()
        composeRule.onNodeWithText("Enable Mobile Data on SIM 1 to retrieve this 312 KB attachment").assertIsDisplayed()
        composeRule
            .onNodeWithTag("retry_mms_download_11")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Got it, sending my photo now").assertIsDisplayed()
        composeRule.onNodeWithText("142 KB / 300 KB · MMS").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_attach_button").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Send MMS").assertIsDisplayed()
        composeRule
            .onNodeWithTag("remove_attachment_0")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Capture/verify golden screenshot via Roborazzi
        val screenshotFile = File("src/test/screenshots/mms_conversation_screen.png")
        composeRule.onRootCapture(screenshotFile)

        // Verify interactions
        composeRule.onNodeWithTag("retry_mms_download_11").performClick()
        assertEquals(11L, retriedMmsId)

        composeRule.onNodeWithTag("conversation_attach_button").performClick()
        assertTrue(attachClicked)

        composeRule.onNodeWithContentDescription("Send MMS").performClick()
        assertTrue(sendClicked)

        composeRule.onNodeWithTag("remove_attachment_0").performClick()
        assertEquals(Uri.fromFile(parkFile).toString(), removedUri)
    }

    @Test
    fun `ConversationMoveRuleScreen renders video poster tile, audio player pill, and MmsUiErrorState card`() {
        val mappedError = MmsErrorMapper.mapSmsManagerError(android.telephony.SmsManager.MMS_ERROR_DATA_DISABLED)
        val state = buildRichMediaConversationState(mappedError)

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("mms_video_part_201", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("mms_audio_part_202", useUnmergedTree = true).assertIsDisplayed()
        composeRule
            .onNodeWithTag("mms_audio_toggle_202", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText(mappedError.resolveTitle(context)).assertIsDisplayed()
        composeRule.onNodeWithText(mappedError.resolveMessage(context)).assertIsDisplayed()
    }

    @Test
    fun `MmsAttachmentRowCard wraps long title and subtitle without clipping at 200 percent font scale`() {
        val longFilename = "annual_medical_insurance_reimbursement_statement_2026.pdf"
        val state = buildAttachmentReflowState(scopedInboxRepository, longFilename)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp).height(844.dp)) {
                        ConversationMoveRuleScreen(state = state)
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("mms_attachment_chip_301", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        composeRule
            .onNodeWithTag("mms_save_part_301", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        val titleLayout = composeRule.assertTextReflowsWithoutClipping(longFilename, requireMultiLine = true)
        assertTrue("Expected wrapped attachment title, got ${titleLayout.lineCount}", titleLayout.lineCount > 1)
        val pdfLabel = context.getString(R.string.inbox_media_pdf_document_label)
        composeRule.assertTextReflowsWithoutClipping(pdfLabel, requireMultiLine = false)
    }

    @Test
    fun `bindConversation suppresses redundant reload after markThreadAsRead and ignores unrelated observer notifications`() {
        val observerFlow = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 8)
        var pageLoadCalls = 0
        var markReadCalls = 0
        val signature =
            com.mysmsapp.privatesms.core.telephony
                .ThreadChangeSignature(5, 5L, 0, 0L, 101, 0)
        val countingRepo =
            createCountingThreadRepo(
                threadRecords = createUnreadSampleRecords(5),
                observerFlow = observerFlow,
                signatureProvider = { signature },
                onPageLoad = { pageLoadCalls += 1 },
                onMarkRead = {
                    markReadCalls += 1
                    observerFlow.tryEmit(Unit)
                },
            )
        val vm =
            LiveConversationViewModel(
                scopedInboxRepository = scopedInboxRepository,
                offlinePassbookRepository = offlinePassbookRepository,
                telephonyThreadRepository = countingRepo,
                outboundSmsCustodyHandler = createNoOpOutboundSmsHandler(),
                ioDispatcher = Dispatchers.Unconfined,
                initialPageSize = 3,
            )

        vm.bindConversation(senderAddress = "+919876543210", threadId = 42L)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.messages.size == 3 && markReadCalls == 1
        }

        // Initial page load is 1 (not 2: markThreadAsRead did NOT trigger a redundant full reload)
        assertEquals(1, pageLoadCalls)
        assertTrue(vm.uiState.value.hasMoreOlderMessages)
        assertEquals(
            listOf("sms:3", "sms:4", "sms:5"),
            vm.uiState.value.messages
                .map { it.sms.messageId },
        )

        val auditRowsBeforeUnrelatedPing =
            runBlocking { db.classificationAuditDao().getAllReachableInAllMessages().size }
        assertEquals(3, auditRowsBeforeUnrelatedPing)

        // Simulate unrelated Thread B arrival: observer fires, but Thread A's signature is unchanged
        observerFlow.tryEmit(Unit)
        Thread.sleep(100)
        assertEquals(1, pageLoadCalls)

        // Load older page and verify chronological prepend + delta evaluation
        vm.loadOlderMessages()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.messages.size == 5
        }
        assertEquals(2, pageLoadCalls)
        assertEquals(false, vm.uiState.value.hasMoreOlderMessages)
        assertEquals(
            listOf("sms:1", "sms:2", "sms:3", "sms:4", "sms:5"),
            vm.uiState.value.messages
                .map { it.sms.messageId },
        )
        val auditRowsAfterOlderPage =
            runBlocking { db.classificationAuditDao().getAllReachableInAllMessages().size }
        assertEquals(5, auditRowsAfterOlderPage)
    }

    @Test
    fun `ConversationMoveRuleScreen does not auto-trigger onLoadOlderMessages on initial open without user scroll`() {
        var loadOlderCalls = 0
        val messages =
            runBlocking {
                scopedInboxRepository.evaluateAndPersistBatch(
                    (1..5).map { idx ->
                        IncomingSms(
                            messageId = "sms:$idx",
                            sender = "+919876543210",
                            body = "Message #$idx",
                            timestampEpochMs = 1_730_000_000_000L + idx * 10_000L,
                            formattedTime = "10:0$idx AM",
                        )
                    },
                )
            }
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919876543210"),
                messages = messages,
                selectedMessageId = "sms:5",
                activeSheetMode = ActiveSheetMode.NONE,
                hasMoreOlderMessages = true,
                isLoadingOlderMessages = false,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onLoadOlderMessages = { loadOlderCalls += 1 },
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(0, loadOlderCalls)
    }

    @Test
    fun `bindConversation catches message arriving during markThreadAsRead via signature check`() {
        val observerFlow = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 8)
        val records = createUnreadSampleRecords(3).toMutableList()
        var currentSig =
            com.mysmsapp.privatesms.core.telephony
                .ThreadChangeSignature(3, 3L, 0, 0L, 101, 0)
        val countingRepo =
            createCountingThreadRepo(
                threadRecords = records,
                observerFlow = observerFlow,
                signatureProvider = { currentSig },
                onPageLoad = {},
                onMarkRead = {
                    // Simulate a new message arriving while markThreadAsRead is executing
                    records +=
                        ThreadSmsRecord(
                            providerId = 4L,
                            threadId = 42L,
                            address = "+919876543210",
                            body = "Arrived during markThreadAsRead",
                            timestampEpochMs = 1_730_000_040_000L,
                            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                            subId = 1,
                            isRead = false,
                        )
                    currentSig =
                        com.mysmsapp.privatesms.core.telephony
                            .ThreadChangeSignature(4, 4L, 0, 0L, 202, 0)
                },
            )
        val vm =
            LiveConversationViewModel(
                scopedInboxRepository = scopedInboxRepository,
                offlinePassbookRepository = offlinePassbookRepository,
                telephonyThreadRepository = countingRepo,
                outboundSmsCustodyHandler = createNoOpOutboundSmsHandler(),
                ioDispatcher = Dispatchers.Unconfined,
                initialPageSize = 10,
            )

        vm.bindConversation(senderAddress = "+919876543210", threadId = 42L)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.messages.size == 4
        }
        assertEquals(
            listOf("sms:1", "sms:2", "sms:3", "sms:4"),
            vm.uiState.value.messages
                .map { it.sms.messageId },
        )
    }

    private fun createMmsReplyTestViewModel(fakeCoordinator: RecordingMmsTransportCoordinator): LiveConversationViewModel {
        val fakeLoader =
            object : MmsAttachmentUriLoader {
                override fun inspectUri(uri: Uri): DraftMmsAttachment =
                    DraftMmsAttachment(
                        uri = uri.toString(),
                        contentType = "image/jpeg",
                        displayName = "lunch_photo.jpg",
                        sizeBytes = 64_000L,
                    )

                override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                    MmsAttachmentInput(
                        contentType = "image/jpeg",
                        bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()),
                        filename = "lunch_photo.jpg",
                    )
            }
        val fakeThreadRepo =
            object : TelephonyThreadRepository {
                override suspend fun resolveThreadId(address: String): Long = 42L

                override suspend fun markThreadAsRead(
                    threadId: Long,
                    fallbackAddress: String?,
                ): Int = 1

                override suspend fun loadMessagesForThread(
                    threadId: Long,
                    fallbackAddress: String?,
                ): List<ThreadSmsRecord> =
                    listOf(
                        ThreadSmsRecord(
                            providerId = 77L,
                            threadId = 42L,
                            address = "+919876543210",
                            body = "",
                            timestampEpochMs = 1_730_000_200_000L,
                            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                            subId = 1,
                            isRead = true,
                            isMms = true,
                            mmsDownloadState = MmsDownloadState.RETRYABLE_FAILURE,
                            mmsContentLocation = "http://mms.carrier.local/dl/77",
                            mmsTransactionId = "TXN-77",
                            mmsMessageSizeBytes = 319_488L,
                        ),
                    )
            }
        val simProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = true

                override fun getActiveSims(): List<ActiveSimSlot> =
                    listOf(
                        ActiveSimSlot(
                            subscriptionId = 1,
                            simSlotIndex = 0,
                            carrierName = "Airtel",
                            displayName = "Airtel",
                            isDefaultSms = true,
                        ),
                    )

                override fun getDefaultSmsSubscriptionId(): Int = 1
            }
        val carrierConfigResolver =
            object : MmsCarrierConfigResolver {
                override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                    MmsCarrierConfig(subscriptionId = subscriptionId, maxMessageSizeBytes = 307_200)
            }
        return LiveConversationViewModel(
            scopedInboxRepository = scopedInboxRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = fakeThreadRepo,
            outboundSmsCustodyHandler = createNoOpOutboundSmsHandler(),
            activeSimProvider = simProvider,
            mmsTransportCoordinator = fakeCoordinator,
            mmsAttachmentUriLoader = fakeLoader,
            mmsCarrierConfigResolver = carrierConfigResolver,
            mmsAttachmentPreparer = MmsAttachmentPreparer(),
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    private fun createNoOpOutboundSmsHandler(): OutboundSmsCustodyHandler {
        val noOpGateway =
            object : SmsTransportGateway {
                override fun sendTextSms(
                    subId: Int,
                    destinationAddress: String,
                    body: String,
                    sentIntent: android.app.PendingIntent?,
                ) = Unit

                override fun downloadMultimediaMessage(
                    subId: Int,
                    contentLocation: String,
                    destinationContentUri: Uri,
                    downloadedIntent: android.app.PendingIntent?,
                ) = Unit
            }
        val noOpNotifications =
            object : com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher {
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
        val noOpSorter =
            object : com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter {
                override val sortingState: kotlinx.coroutines.flow.StateFlow<com.mysmsapp.privatesms.core.model.InboxSortingState> =
                    MutableStateFlow(
                        com.mysmsapp.privatesms.core.model.InboxSortingState
                            .UpToDate(0),
                    )

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit
            }
        return OutboundSmsCustodyHandler(context, noOpGateway, noOpNotifications, noOpSorter)
    }

    private fun buildRichMediaConversationState(
        mappedError: com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState,
    ): ConversationMoveUiState {
        val evaluatedMessages =
            runBlocking {
                scopedInboxRepository.evaluateAndPersistBatch(
                    listOf(
                        IncomingSms(
                            messageId = "mms:20",
                            sender = "Aarav",
                            body = "Clip and voice memo attached",
                            timestampEpochMs = 1_730_000_300_000L,
                            formattedTime = "3:05 PM",
                        ),
                        IncomingSms(
                            messageId = "mms:21",
                            sender = "Aarav",
                            body = "",
                            timestampEpochMs = 1_730_000_360_000L,
                            formattedTime = "3:06 PM",
                        ),
                    ),
                )
            }
        return ConversationMoveUiState(
            threadHeader = TraiHeaderParser.parse("Aarav"),
            dateLabel = "Today",
            messages = evaluatedMessages,
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            mmsMetaByMessageId =
                mapOf(
                    "mms:20" to
                        MmsMessageMeta(
                            mmsId = 20L,
                            parts =
                                listOf(
                                    ThreadMmsPart(
                                        partId = 201L,
                                        partUri = Uri.parse("content://mms/part/201"),
                                        contentType = "video/mp4",
                                        filename = "clip.mp4",
                                    ),
                                    ThreadMmsPart(
                                        partId = 202L,
                                        partUri = Uri.parse("content://mms/part/202"),
                                        contentType = "audio/mp4",
                                        filename = "voice_note.m4a",
                                    ),
                                ),
                            downloadState = MmsDownloadState.DOWNLOADED,
                        ),
                    "mms:21" to
                        MmsMessageMeta(
                            mmsId = 21L,
                            parts = emptyList(),
                            downloadState = MmsDownloadState.RETRYABLE_FAILURE,
                            errorState = mappedError,
                            contentLocation = "http://mms.carrier.local/dl/21",
                            transactionId = "TXN-21",
                        ),
                ),
            isSmsRoleHeld = true,
        )
    }

    private fun createSamplePng(
        file: File,
        width: Int,
        height: Int,
        color: Int,
    ): File {
        val bmp = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        file.outputStream().use { out ->
            bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        }
        bmp.recycle()
        return file
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onRootCapture(file: File) {
        onNodeWithTag("conversation_reply_bar").assertIsDisplayed()
        onAllNodes(
            androidx.compose.ui.test
                .isRoot(),
        )[0].captureRoboImage(file)
    }

    private fun createUnreadSampleRecords(count: Int): List<ThreadSmsRecord> =
        (1..count).map { idx ->
            ThreadSmsRecord(
                providerId = idx.toLong(),
                threadId = 42L,
                address = "+919876543210",
                body = "Unread message #$idx",
                timestampEpochMs = 1_730_000_000_000L + idx * 10_000L,
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                subId = 1,
                isRead = false,
            )
        }

    private fun createCountingThreadRepo(
        threadRecords: List<ThreadSmsRecord>,
        observerFlow: kotlinx.coroutines.flow.Flow<Unit>,
        signatureProvider: () -> com.mysmsapp.privatesms.core.telephony.ThreadChangeSignature,
        onPageLoad: () -> Unit,
        onMarkRead: () -> Unit,
    ): TelephonyThreadRepository =
        object : TelephonyThreadRepository {
            override suspend fun resolveThreadId(address: String): Long = 42L

            override suspend fun loadMessagesForThread(
                threadId: Long,
                fallbackAddress: String?,
            ): List<ThreadSmsRecord> = threadRecords

            override suspend fun loadMessagesPageForThread(
                threadId: Long,
                fallbackAddress: String?,
                beforeTimestampEpochMs: Long?,
                pageSize: Int,
                beforeCursor: com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor?,
            ): com.mysmsapp.privatesms.core.telephony.ThreadMessagePage {
                onPageLoad()
                return super.loadMessagesPageForThread(
                    threadId = threadId,
                    fallbackAddress = fallbackAddress,
                    beforeTimestampEpochMs = beforeTimestampEpochMs,
                    pageSize = pageSize,
                    beforeCursor = beforeCursor,
                )
            }

            override suspend fun readThreadSignature(
                threadId: Long,
                fallbackAddress: String?,
            ): com.mysmsapp.privatesms.core.telephony.ThreadChangeSignature = signatureProvider()

            override suspend fun markThreadAsRead(
                threadId: Long,
                fallbackAddress: String?,
            ): Int {
                onMarkRead()
                return threadRecords.size
            }

            override fun observeSmsChanges(): kotlinx.coroutines.flow.Flow<Unit> = observerFlow
        }
}

private fun buildAttachmentReflowState(
    scopedInboxRepository: ScopedInboxRepository,
    longFilename: String,
): ConversationMoveUiState {
    val evaluated =
        runBlocking {
            scopedInboxRepository.evaluateAndPersistBatch(
                listOf(
                    IncomingSms(
                        messageId = "mms:30",
                        sender = "Priya Sharma",
                        body = "",
                        timestampEpochMs = 1_730_000_400_000L,
                        formattedTime = "4:10 PM",
                    ),
                ),
            )
        }
    return ConversationMoveUiState(
        threadHeader = TraiHeaderParser.parse("Priya Sharma"),
        dateLabel = "Today",
        messages = evaluated,
        selectedMessageId = null,
        activeSheetMode = ActiveSheetMode.NONE,
        mmsMetaByMessageId =
            mapOf(
                "mms:30" to
                    MmsMessageMeta(
                        mmsId = 30L,
                        parts =
                            listOf(
                                ThreadMmsPart(
                                    partId = 301L,
                                    partUri = Uri.parse("content://mms/part/301"),
                                    contentType = "application/pdf",
                                    filename = longFilename,
                                ),
                            ),
                        downloadState = MmsDownloadState.DOWNLOADED,
                    ),
            ),
        isSmsRoleHeld = true,
    )
}

private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.assertTextReflowsWithoutClipping(
    text: String,
    requireMultiLine: Boolean,
): TextLayoutResult {
    val layouts = mutableListOf<TextLayoutResult>()
    val resolved =
        onNodeWithText(text, useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts) == true
    assertTrue("Expected TextLayoutResult for '$text'", resolved && layouts.isNotEmpty())
    val layout = layouts.first()
    if (requireMultiLine) {
        assertTrue("Expected wrapped text for '$text', got ${layout.lineCount}", layout.lineCount > 1)
    }
    assertFalse("Expected '$text' without height overflow", layout.didOverflowHeight)
    for (line in 0 until layout.lineCount) {
        assertFalse("Expected line $line of '$text' not to be ellipsized", layout.isLineEllipsized(line))
    }
    return layout
}

private class RecordingMmsTransportCoordinator : MmsTransportCoordinator {
    override val transferStates = MutableStateFlow<Map<String, MmsTransferState>>(emptyMap())
    val sentRequests = ArrayList<OutboundMmsRequest>()
    val retriedNotifications = ArrayList<Pair<Long, String>>()

    override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
        sentRequests += request
        return MmsSubmissionResult.InFlight(
            transferId = "tx-send-${sentRequests.size}",
            mmsId = 500L + sentRequests.size,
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
    ): MmsSubmissionResult {
        retriedNotifications += notificationMmsId to contentLocation
        return MmsSubmissionResult.InFlight(
            transferId = "tx-dl-$notificationMmsId",
            mmsId = notificationMmsId,
            stagedContentUri = Uri.parse("content://mms/staged/dl"),
            slotId = "slot-dl",
        )
    }

    override fun retryFailedOutboundMms(
        mmsId: Long,
        subscriptionIdOverride: Int?,
    ): MmsSubmissionResult =
        MmsSubmissionResult.InFlight(
            transferId = "tx-retry-$mmsId",
            mmsId = mmsId,
            stagedContentUri = Uri.parse("content://mms/staged/retry"),
            slotId = "slot-retry",
        )

    override fun onPendingIntentResult(
        transferId: String,
        resultCode: Int,
        responseData: ByteArray?,
        httpStatusCode: Int,
    ) {
        // No-op in test
    }
}
