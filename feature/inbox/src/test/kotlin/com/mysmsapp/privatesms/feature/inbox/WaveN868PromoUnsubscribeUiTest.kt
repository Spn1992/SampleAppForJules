package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.provider.Telephony
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.PromoOptOutStore
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.component.PromoUnsubscribeDialogTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.PromoOptOutClassifier
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.model.PromoOptOutRecord
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN868PromoUnsubscribeUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleMessage(
        id: String = "sms:1",
        sender: String,
        body: String,
        category: SmsCategory = SmsCategory.PROMOTIONS,
    ): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse(sender)
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = sender,
                    body = body,
                    timestampEpochMs = 1_766_000_000_000L,
                    formattedTime = "10:00 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = id,
                    category = category,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = if (category == SmsCategory.PROMOTIONS) 0.95 else 0.0,
                    confidence = 0.95,
                    traiHeader = header,
                    normalizedTemplateHash = "hash-$id",
                    winningRuleId = "rule-$category",
                    rulePackVersion = "1.0.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Sender classification",
                            traiPriorWeight = 0.0,
                            winningRuleId = "rule-$category",
                            winningSignalSummary = "Classified message",
                            compactCardSummary = category.name,
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )
    }

    private fun sampleSim(): ActiveSimSlot =
        ActiveSimSlot(
            subscriptionId = 1,
            simSlotIndex = 0,
            carrierName = "Airtel",
            displayName = "Airtel",
            isDefaultSms = true,
        )

    private fun testActionBridge(
        onConfirmSendPromoStop: (() -> Unit)? = null,
        onConfirmLocalPromoMute: (() -> Unit)? = null,
        onUndoPromoOptOut: (() -> Unit)? = null,
    ): ConversationActionBridge =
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
            onConfirmSendPromoStop = onConfirmSendPromoStop,
            onConfirmLocalPromoMute = onConfirmLocalPromoMute,
            onUndoPromoOptOut = onUndoPromoOptOut,
        )

    @Test
    fun promotionalThread_showsBanner_whilePersonalAndSpamThreadsAreUnchanged() {
        val promoState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("56161"),
                messages =
                    listOf(
                        sampleMessage(
                            sender = "56161",
                            body = "Flat 30% OFF today! Reply STOP to unsubscribe.",
                            category = SmsCategory.PROMOTIONS,
                        ),
                    ),
                selectedMessageId = null,
                availableSims = listOf(sampleSim()),
                selectedSubscriptionId = 1,
                isSmsRoleHeld = true,
            )

        val personalState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+15551234567"),
                messages =
                    listOf(
                        sampleMessage(
                            sender = "+15551234567",
                            body = "Hey, let's stop by the coffee shop later!",
                            category = SmsCategory.PERSONAL,
                        ),
                    ),
                selectedMessageId = null,
                isSmsRoleHeld = true,
            )

        val spamState = promoState.copy(isSpamThread = true)

        var currentState by mutableStateOf(promoState)
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = currentState)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("promo_opt_out_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("promo_opt_out_unsubscribe_btn").assertIsDisplayed()

        // Personal thread must NOT show promotional opt-out banner
        composeRule.runOnIdle { currentState = personalState }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("promo_opt_out_banner").assertCountEquals(0)

        // Spam-quarantined thread must NOT show promotional opt-out banner
        composeRule.runOnIdle { currentState = spamState }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("promo_opt_out_banner").assertCountEquals(0)
    }

    @Test
    fun optionsSheetAndDetailsSheet_showUnsubscribeRowForPromotionalThreads() {
        var optionsClicks = 0
        var detailsClicks = 0
        var showDetailsSheet by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                if (!showDetailsSheet) {
                    ConversationOptionsSheet(
                        isGroupMmsThread = false,
                        canSelectMessages = true,
                        triageActions =
                            ConversationTopBarTriageActions(
                                isMuted = false,
                                showEmptySpam = false,
                                showPromoUnsubscribe = true,
                                isPromoOptedOut = false,
                                onRequestPromoUnsubscribe = { optionsClicks += 1 },
                            ),
                        onDismiss = {},
                        onOpenThreadGallery = {},
                        onRenameGroup = {},
                        onSelectMessages = {},
                        onOpenDetailsAndPrivacy = {},
                        onMoveConversationToTrash = {},
                    )
                } else {
                    ConversationDetailsAndPrivacySheet(
                        isGroupMmsThread = false,
                        triageActions =
                            ConversationTopBarTriageActions(
                                isMuted = false,
                                showEmptySpam = false,
                                showPromoUnsubscribe = true,
                                isPromoOptedOut = false,
                                onRequestPromoUnsubscribe = { detailsClicks += 1 },
                            ),
                        onDismiss = {},
                        onLockConversationToVault = {},
                        onBlockSender = {},
                        onReportSpam1909 = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_menu_unsubscribe").assertIsDisplayed().performClick()
        assertEquals(1, optionsClicks)

        composeRule.runOnIdle { showDetailsSheet = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_details_menu_unsubscribe").assertIsDisplayed().performClick()
        assertEquals(1, detailsClicks)
    }

    @Test
    @Suppress("LongMethod")
    fun replyCapableSender_requiresExplicitConfirmation_showsExactStopTextAndSimSlot_andSupportsUndo() {
        var confirmStopCalls = 0
        var confirmMuteCalls = 0
        var undoCalls = 0

        lateinit var updateState: (ConversationMoveUiState) -> Unit
        val initialState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("56161"),
                messages =
                    listOf(
                        sampleMessage(
                            sender = "56161",
                            body = "Weekend sale! Reply STOP to unsubscribe.",
                            category = SmsCategory.PROMOTIONS,
                        ),
                    ),
                selectedMessageId = null,
                availableSims = listOf(sampleSim()),
                selectedSubscriptionId = 1,
                isSmsRoleHeld = true,
            )

        var currentState by mutableStateOf(initialState)
        updateState = { currentState = it }
        currentState =
            initialState.copy(
                actionBridge =
                    testActionBridge(
                        onConfirmSendPromoStop = {
                            confirmStopCalls += 1
                            updateState(
                                currentState.copy(
                                    promoOptOutRecord =
                                        PromoOptOutRecord(
                                            normalizedSenderKey = "56161",
                                            rawSender = "56161",
                                            mode = PromoOptOutMode.STOP_SMS_SENT,
                                            optedOutAtEpochMillis = 1_766_000_010_000L,
                                        ),
                                ),
                            )
                        },
                        onConfirmLocalPromoMute = { confirmMuteCalls += 1 },
                        onUndoPromoOptOut = {
                            undoCalls += 1
                            updateState(currentState.copy(promoOptOutRecord = null))
                        },
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = currentState)
            }
        }
        composeRule.waitForIdle()

        // Tap Unsubscribe -> opens explicit confirmation dialog; MUST NOT send STOP yet
        composeRule.onNodeWithTag("promo_opt_out_unsubscribe_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(0, confirmStopCalls)
        assertEquals(0, confirmMuteCalls)

        composeRule.onNodeWithTag(PromoUnsubscribeDialogTestTags.DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PromoUnsubscribeDialogTestTags.STOP_PREVIEW)
            .assertIsDisplayed()
            .assertTextContains(PromoOptOutClassifier.STOP_SMS_TEXT, substring = true)
        composeRule
            .onNodeWithTag(PromoUnsubscribeDialogTestTags.SIM_SLOT_ROW)
            .assertIsDisplayed()
            .assertTextContains("SIM 1", substring = true)

        // Confirm sending STOP
        composeRule.onNodeWithTag(PromoUnsubscribeDialogTestTags.CONFIRM_SEND_STOP_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, confirmStopCalls)
        assertEquals(0, confirmMuteCalls)
        assertEquals("Existing SMS messages must never be deleted", 1, currentState.messages.size)

        // Opted Out badge & Undo CTA appear
        composeRule.onNodeWithTag("promo_opted_out_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("promo_opted_out_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("promo_opt_out_undo_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(1, undoCalls)
        composeRule.onNodeWithTag("promo_opt_out_unsubscribe_btn").assertIsDisplayed()
    }

    @Test
    @Suppress("LongMethod")
    fun oneWayAlphanumericSender_andNonDefaultSmsRole_offerLocalPromoMuteWithoutSendingSms() {
        var confirmStopCalls = 0
        var confirmMuteCalls = 0

        val initialState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("VM-SWIGGY-P"),
                messages =
                    listOf(
                        sampleMessage(
                            sender = "VM-SWIGGY-P",
                            body = "Flat Rs.150 OFF on Swiggy tonight!",
                            category = SmsCategory.PROMOTIONS,
                        ),
                    ),
                selectedMessageId = null,
                availableSims = listOf(sampleSim()),
                selectedSubscriptionId = 1,
                isSmsRoleHeld = true,
            )

        var currentState by mutableStateOf(initialState)
        currentState =
            initialState.copy(
                actionBridge =
                    testActionBridge(
                        onConfirmSendPromoStop = { confirmStopCalls += 1 },
                        onConfirmLocalPromoMute = {
                            confirmMuteCalls += 1
                            currentState =
                                currentState.copy(
                                    promoOptOutRecord =
                                        PromoOptOutRecord(
                                            normalizedSenderKey = "VM-SWIGGY-P",
                                            rawSender = "VM-SWIGGY-P",
                                            mode = PromoOptOutMode.LOCAL_PROMO_MUTE,
                                            optedOutAtEpochMillis = 1_766_000_020_000L,
                                        ),
                                )
                        },
                        onUndoPromoOptOut = { currentState = currentState.copy(promoOptOutRecord = null) },
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = currentState)
            }
        }
        composeRule.waitForIdle()

        // 1. One-way TRAI -P sender must NOT offer Send STOP; must offer local promo mute
        composeRule.onNodeWithTag("promo_opt_out_unsubscribe_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PromoUnsubscribeDialogTestTags.DIALOG).assertIsDisplayed()
        composeRule.onAllNodesWithTag(PromoUnsubscribeDialogTestTags.CONFIRM_SEND_STOP_BUTTON).assertCountEquals(0)
        composeRule
            .onNodeWithTag(PromoUnsubscribeDialogTestTags.CONFIRM_LOCAL_MUTE_BUTTON)
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(0, confirmStopCalls)
        assertEquals(1, confirmMuteCalls)
        composeRule.onNodeWithTag("promo_opted_out_badge").assertIsDisplayed()

        // 2. Reply-capable short code when NOT default SMS app must also fall back to local mute
        composeRule.runOnIdle {
            currentState =
                currentState.copy(
                    threadHeader = TraiHeaderParser.parse("56161"),
                    promoOptOutRecord = null,
                    isSmsRoleHeld = false,
                )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("promo_opt_out_unsubscribe_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag(PromoUnsubscribeDialogTestTags.CONFIRM_SEND_STOP_BUTTON).assertCountEquals(0)
        composeRule.onNodeWithTag(PromoUnsubscribeDialogTestTags.CONFIRM_LOCAL_MUTE_BUTTON).assertIsDisplayed()
    }

    @Test
    @Suppress("LongMethod")
    fun liveConversationViewModel_dispatchesStopViaCustodyHandler_persistsOptOut_andSupportsUndoWithoutDeletingSms() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val promoOptOutStore = PromoOptOutStore(db.appMetadataDao())
                val sentPayloads = mutableListOf<Pair<String, String>>()
                val custodyHandler =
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
                                    sentPayloads.add(destinationAddress to body)
                                }

                                override fun downloadMultimediaMessage(
                                    subId: Int,
                                    contentLocation: String,
                                    destinationContentUri: Uri,
                                    downloadedIntent: PendingIntent?,
                                ) = Unit
                            },
                        notificationDispatcher =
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
                            },
                        backgroundInboxSorter =
                            object : BackgroundInboxSorter {
                                override val sortingState: StateFlow<InboxSortingState> =
                                    MutableStateFlow(InboxSortingState.UpToDate(0))

                                override fun syncAuthorizationState() = Unit

                                override fun startInitialSortIfAuthorized() = Unit
                            },
                    )

                val initialRecord =
                    ThreadSmsRecord(
                        providerId = 901L,
                        threadId = 42L,
                        address = "56161",
                        body = "Mega sale! Reply STOP to unsubscribe.",
                        timestampEpochMs = 1_766_000_000_000L,
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                    )
                val threadRepo = FakeInMemoryTelephonyThreadRepository(listOf(initialRecord), resolvedThreadId = 42L)
                val roleController =
                    object : SmsRoleController {
                        override val packageName: String = context.packageName
                        override val sdkInt: Int = 34

                        override fun isSmsRoleAvailable(): Boolean = true

                        override fun isSmsRoleHeld(): Boolean = true

                        override fun isNotificationsPermissionGranted(): Boolean = true

                        override fun createRequestSmsRoleIntent(): android.content.Intent = android.content.Intent()

                        override fun createAppInfoSettingsIntent(): android.content.Intent = android.content.Intent()
                    }
                val viewModel =
                    LiveConversationViewModel(
                        scopedInboxRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined),
                        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao()),
                        telephonyThreadRepository = threadRepo,
                        outboundSmsCustodyHandler = custodyHandler,
                        smsRoleController = roleController,
                        appMetadataDao = db.appMetadataDao(),
                        starredMessageDao = db.starredMessageDao(),
                        ioDispatcher = Dispatchers.Unconfined,
                    )

                viewModel.bindConversation(senderAddress = "56161", threadId = 42L)
                viewModel.confirmSendPromoStop()

                val persistedStop = promoOptOutStore.getOptOut("56161")
                assertNotNull(persistedStop)
                assertEquals(PromoOptOutMode.STOP_SMS_SENT, persistedStop!!.mode)
                assertTrue(
                    "Expected STOP SMS to be dispatched to 56161",
                    sentPayloads.any { it.first == "56161" && it.second == PromoOptOutClassifier.STOP_SMS_TEXT },
                )
                assertFalse(
                    "Existing inbound SMS must not be deleted",
                    threadRepo.loadMessagesForThread(42L, "56161").isEmpty(),
                )

                viewModel.undoPromoOptOut()
                assertNull(promoOptOutStore.getOptOut("56161"))

                val sendsBeforeLocalMute = sentPayloads.size
                viewModel.confirmLocalPromoMute()
                val persistedMute = promoOptOutStore.getOptOut("56161")
                assertNotNull(persistedMute)
                assertEquals(PromoOptOutMode.LOCAL_PROMO_MUTE, persistedMute!!.mode)
                assertEquals("Local promo mute must not send any SMS", sendsBeforeLocalMute, sentPayloads.size)
            } finally {
                db.close()
            }
        }
}
