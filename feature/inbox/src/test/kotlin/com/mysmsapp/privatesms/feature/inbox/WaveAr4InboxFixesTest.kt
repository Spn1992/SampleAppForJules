package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveAr4InboxFixesTest {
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
    fun defaultSmsRoleBanner_exposesPoliteLiveRegionWhenInactive() {
        composeRule.setContent {
            MySmsTheme {
                DefaultSmsRoleBanner(
                    isDefaultSmsApp = false,
                    inventory =
                        VaultTrashInventory(
                            vaultConversationCount = 1,
                            vaultMessageCount = 2,
                            vaultMmsPhotoCount = 0,
                            isVaultBiometricLocked = false,
                            recycleBinMessageCount = 0,
                            recycleBinMmsCount = 0,
                            recycleBinLeadItemTitle = null,
                            hiddenThreads = emptyList(),
                        ),
                    onOpenGuidedOffboarding = {},
                    onRequestDefaultSmsRole = {},
                )
            }
        }

        composeRule
            .onNodeWithTag("role_banner_not_default")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithTag("role_banner_not_default_status")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun conversationScreen_exposesBubbleButtonRolesQuickReplyToggleableStateAndSimpleCharactersChip() {
        val header = TraiHeaderParser.parse("+919876543210")
        val incoming = sampleEvaluatedMessage("m1", "+919876543210", "Hello there")
        val outbound = sampleEvaluatedMessage("m2", "+919876543210", "Hi back")
        var toggledSimpleChars: Boolean? = null

        composeRule.setContent {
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
                                        ),
                                ),
                            replyDraft = "Smart \u201Cquotes\u201D reply",
                            simpleCharactersEnabled = false,
                            chatFontScale = 1.4f,
                        ),
                    onToggleSimpleCharacters = { toggledSimpleChars = it },
                )
            }
        }

        composeRule
            .onNodeWithTag("sms_bubble_m1")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        composeRule
            .onNodeWithTag("outbound_sms_bubble_m2")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))

        composeRule
            .onNodeWithTag("conversation_quick_reply_toggle_button")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .performClick()
        composeRule
            .onNodeWithTag("conversation_quick_reply_toggle_button")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))

        composeRule
            .onNodeWithTag("conversation_segment_counter")
            .assertIsDisplayed()
            .assertTextContains("Unicode", substring = true)

        composeRule
            .onNodeWithTag("conversation_simple_characters_chip")
            .assertIsDisplayed()
            .performClick()
        assertEquals(true, toggledSimpleChars)
    }

    @Test
    fun urlSafetyConfirmationDialog_usesPrivateSmsAlertDialogWithHeadingAndAllActions() {
        val assessment =
            ConversationLinkDetector.assessUrlSafety(
                url = "http://bit.ly/test",
                isSavedContact = false,
                isOtpMessage = true,
                hasPhishingBanner = false,
            )
        var openClicked = false
        var copyClicked = false
        var cancelClicked = false

        composeRule.setContent {
            MySmsTheme {
                UrlSafetyConfirmationDialog(
                    assessment = assessment,
                    onOpenInBrowser = { openClicked = true },
                    onCopyLink = { copyClicked = true },
                    onDismiss = { cancelClicked = true },
                )
            }
        }

        composeRule.onNodeWithTag("conversation_url_safety_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_url_safety_copy").performClick()
        composeRule.onNodeWithTag("conversation_url_safety_open").performClick()
        composeRule.onNodeWithTag("conversation_url_safety_cancel").performClick()

        assertTrue(copyClicked)
        assertTrue(openClicked)
        assertTrue(cancelClicked)
    }

    @Test
    fun liveConversationViewModel_clampsAndPersistsChatFontScaleAndSimpleCharacters() =
        runBlocking {
            val vm = createViewModel()
            vm.onChatFontScaleChanged(3.5f)
            assertEquals(CHAT_FONT_SCALE_MAX, vm.uiState.value.chatFontScale, 0.001f)

            vm.onChatFontScaleChanged(0.2f)
            assertEquals(CHAT_FONT_SCALE_MIN, vm.uiState.value.chatFontScale, 0.001f)

            vm.onChatFontScaleChanged(1.35f)
            vm.setSimpleCharactersEnabled(true)

            val reloadedVm = createViewModel()
            composeRule.waitUntil(timeoutMillis = 3_000L) {
                reloadedVm.uiState.value.simpleCharactersEnabled &&
                    reloadedVm.uiState.value.chatFontScale == 1.35f
            }
            assertEquals(1.35f, reloadedVm.uiState.value.chatFontScale, 0.001f)
            assertTrue(reloadedVm.uiState.value.simpleCharactersEnabled)
        }

    @Test
    fun liveConversationViewModel_blocksMmsSendInsteadOfSilentlyDroppingUnreadableAttachment() {
        val goodUri = "content://media/external/images/media/101"
        val badUri = "content://media/external/images/media/102"
        val sentRequests = mutableListOf<OutboundMmsRequest>()
        val coordinator =
            object : MmsTransportCoordinator {
                override val transferStates: StateFlow<Map<String, MmsTransferState>> =
                    MutableStateFlow(emptyMap())

                override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
                    sentRequests += request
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
                        displayName = if (uri.toString() == goodUri) "photo.jpg" else "corrupt.jpg",
                        contentType = "image/jpeg",
                        sizeBytes = 1024L,
                    )

                override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? =
                    if (uri.toString() == goodUri) {
                        MmsAttachmentInput(
                            contentType = "image/jpeg",
                            bytes = byteArrayOf(1, 2, 3, 4),
                            filename = "photo.jpg",
                        )
                    } else {
                        null
                    }
            }

        val vm =
            createViewModel(
                mmsTransportCoordinator = coordinator,
                mmsAttachmentUriLoader = loader,
            )
        vm.bindConversation(senderAddress = "+919876543210", threadId = 10L)
        vm.onAddAttachments(listOf(Uri.parse(goodUri), Uri.parse(badUri)))
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.pendingAttachments.size == 2
        }

        vm.onSendReply()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.mmsStatusMessage != null && !vm.uiState.value.isSendingReply
        }

        assertEquals(0, sentRequests.size)
        assertNotNull(vm.uiState.value.mmsStatusMessage)
        assertTrue(
            vm.uiState.value.mmsStatusMessage!!
                .contains("corrupt.jpg"),
        )
        assertTrue(vm.uiState.value.canRetryReplySend)
    }

    @Test
    fun conversationScreen_hidesSimpleCharactersChipWhenToggleCallbackIsNull() {
        val header = TraiHeaderParser.parse("+919876543210")
        val incoming = sampleEvaluatedMessage("m1", "+919876543210", "Hello there")

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = header,
                            messages = listOf(incoming),
                            selectedMessageId = null,
                            activeSheetMode = ActiveSheetMode.NONE,
                            replyDraft = "Smart \u201Cquotes\u201D reply",
                            simpleCharactersEnabled = false,
                        ),
                    onToggleSimpleCharacters = null,
                )
            }
        }

        composeRule
            .onNodeWithTag("conversation_simple_characters_chip")
            .assertDoesNotExist()
    }

    @Test
    fun liveConversationViewModel_cancelsPreviousChatFontScalePersistJobOnRapidUpdates() {
        val recordedFontScaleUpserts = CopyOnWriteArrayList<String>()
        val recordingDao =
            object : AppMetadataDao {
                override fun observeByKey(key: String): Flow<AppMetadataEntity?> = flowOf(null)

                override suspend fun getByKey(key: String): AppMetadataEntity? = null

                override suspend fun upsert(entity: AppMetadataEntity) {
                    if (entity.metadataKey == KEY_CHAT_FONT_SCALE) {
                        recordedFontScaleUpserts += entity.metadataValue
                    }
                }

                override suspend fun deleteByKey(key: String) = Unit
            }
        val vm =
            LiveConversationViewModel(
                scopedInboxRepository = scopedInboxRepository,
                offlinePassbookRepository = offlinePassbookRepository,
                telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(emptyList(), resolvedThreadId = 10L),
                outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                appMetadataDao = recordingDao,
                ioDispatcher = Dispatchers.Unconfined,
                draftSaveDebounceMs = 50L,
            )

        vm.onChatFontScaleChanged(1.1f)
        vm.onChatFontScaleChanged(1.3f)
        vm.onChatFontScaleChanged(1.6f)

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

        assertEquals(1.6f, vm.uiState.value.chatFontScale, 0.001f)
        assertEquals(listOf("1.6"), recordedFontScaleUpserts.toList())
    }

    private fun createViewModel(
        mmsTransportCoordinator: MmsTransportCoordinator? = null,
        mmsAttachmentUriLoader: MmsAttachmentUriLoader? = null,
    ): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = scopedInboxRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(emptyList(), resolvedThreadId = 10L),
            outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
            mmsTransportCoordinator = mmsTransportCoordinator,
            mmsAttachmentUriLoader = mmsAttachmentUriLoader,
            appMetadataDao = db.appMetadataDao(),
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
        )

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
