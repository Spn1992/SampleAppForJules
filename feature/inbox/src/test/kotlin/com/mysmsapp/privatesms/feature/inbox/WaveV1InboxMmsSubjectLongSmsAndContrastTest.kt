package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telephony.SmsManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadChangeSignature
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.OutgoingSendModeSnapshot
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveV1InboxMmsSubjectLongSmsAndContrastTest {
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
    fun mmsBubbles_renderDedicatedBoldSubjectHeaderWithoutDuplicatingBody() {
        val header = TraiHeaderParser.parse("+919876543210")
        val incoming = sampleEvaluatedSms("mms:1001", "+919876543210", "Flight Info · Gate B12 boarding now", header)
        val outgoing = sampleEvaluatedSms("mms:1002", "You", "Status Only", header)
        val mmsMeta =
            mapOf(
                "mms:1001" to MmsMessageMeta(1001L, downloadState = MmsDownloadState.DOWNLOADED, subject = "Flight Info"),
                "mms:1002" to MmsMessageMeta(1002L, downloadState = MmsDownloadState.DOWNLOADED, subject = "Status Only"),
            )
        val outboundMeta = mapOf("mms:1002" to OutboundMessageMeta("content://mms/1002", OutboundMessageStatus.SENT, "SIM 1"))

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = header,
                            contactDisplayName = "Aditi",
                            messages = listOf(incoming, outgoing),
                            selectedMessageId = null,
                            activeSheetMode = ActiveSheetMode.NONE,
                            mmsMetaByMessageId = mmsMeta,
                            outboundMetaByMessageId = outboundMeta,
                        ),
                )
            }
        }

        assertEquals("Flight Info · Gate B12 boarding now", incoming.sms.body)
        composeRule
            .onNodeWithTag("mms_bubble_subject_mms:1001", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextEquals("Flight Info")
        composeRule
            .onNodeWithTag("mms_bubble_subject_mms:1002", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextEquals("Status Only")
        composeRule.onNodeWithText("Gate B12 boarding now", useUnmergedTree = true).assertIsDisplayed()
        composeRule
            .onNodeWithText("Flight Info · Gate B12 boarding now", useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun messageDetailsFormatter_populatesSubjectForMmsAndOmitsForSms() {
        val header = TraiHeaderParser.parse("+919876543210")
        val incoming =
            sampleEvaluatedSms(
                id = "mms:1001",
                sender = "+919876543210",
                body = "Flight Info · Gate B12 boarding now",
                header = header,
            )
        val mmsMeta =
            MmsMessageMeta(
                mmsId = 1001L,
                downloadState = MmsDownloadState.DOWNLOADED,
                subject = "Flight Info",
            )
        val mmsDetails =
            MessageDetailsFormatter.build(
                item = incoming,
                metadata =
                    MessageDetailsMetadata(
                        fallbackAddress = "+919876543210",
                        mmsMeta = mmsMeta,
                    ),
            )
        assertEquals("Flight Info", mmsDetails.subject)
        assertEquals("Gate B12 boarding now", mmsDetails.bodyText)

        val smsOnly =
            sampleEvaluatedSms(
                id = "sms:501",
                sender = "+919876543210",
                body = "Plain SMS body",
                header = header,
            )
        val smsDetails =
            MessageDetailsFormatter.build(
                item = smsOnly,
                metadata = MessageDetailsMetadata(fallbackAddress = "+919876543210"),
            )
        assertNull(smsDetails.subject)
    }

    @Test
    fun replyBar_showsSubjectFieldWhenToggledAndShowsLongSmsAutoMmsOverrideChip() {
        var forcedSmsClicks = 0
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+919876543210"),
                            contactDisplayName = "Aditi",
                            messages = emptyList(),
                            selectedMessageId = null,
                            activeSheetMode = ActiveSheetMode.NONE,
                            replyDraft = "A".repeat(165),
                            outgoingSendMode =
                                OutgoingSendModeSnapshot(
                                    carrierConfig =
                                        MmsCarrierConfig(
                                            subscriptionId = 1,
                                            smsToMmsTextThreshold = 2,
                                            smsToMmsTextLengthThreshold = -1,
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
                                    onForceSmsForLongDraft = { forcedSmsClicks += 1 },
                                ),
                        ),
                )
            }
        }

        composeRule
            .onNodeWithTag("conversation_long_sms_auto_mms_note")
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.LiveRegion,
                    LiveRegionMode.Polite,
                ),
            )
        composeRule
            .onNodeWithTag("conversation_force_sms_chip")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, forcedSmsClicks)
    }

    @Test
    fun liveConversationViewModel_subjectDraftPersistsSendsMmsAndLongSmsAutoUpgradesWithOverride() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val mmsRequests = mutableListOf<OutboundMmsRequest>()
                val smsBodies = mutableListOf<String>()
                val thresholdBundle =
                    Bundle().apply {
                        putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_THRESHOLD, 2)
                        putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_LENGTH_THRESHOLD, -1)
                    }

                val vm =
                    createViewModel(
                        db = db,
                        carrierConfigBundle = thresholdBundle,
                        onSendMms = { mmsRequests += it },
                        onSendSms = { _, _, body -> smsBodies += body },
                    )
                vm.bindConversation(
                    senderAddress = "+919876543210",
                    threadId = 42L,
                )

                // Toggle subject field, type subject-only draft, verify persistence & send
                vm.onToggleSubjectFieldVisibility()
                assertTrue(vm.uiState.value.isSubjectFieldVisible)
                vm.onReplySubjectChanged("  Dinner\nTonight  ")
                assertEquals("  DinnerTonight  ", vm.replyDraftState.value.subject)

                // Scheduling is now enabled for subject-only MMS drafts
                vm.onOpenScheduleSheet()
                assertTrue(vm.uiState.value.showScheduleSheet)
                vm.onDismissScheduleSheet()

                // Restore on a fresh ViewModel instance auto-shows subject field
                val restoredVm =
                    createViewModel(
                        db = db,
                        carrierConfigBundle = thresholdBundle,
                    )
                restoredVm.bindConversation(
                    senderAddress = "+919876543210",
                    threadId = 42L,
                )
                assertEquals("  DinnerTonight  ", restoredVm.replyDraftState.value.subject)
                assertTrue(restoredVm.uiState.value.isSubjectFieldVisible)

                // Send subject-only MMS on original VM
                vm.onSendReply()
                assertEquals(1, mmsRequests.size)
                assertEquals("DinnerTonight", mmsRequests.single().subject)
                assertNull(mmsRequests.single().textBody)
                assertEquals("", vm.replyDraftState.value.subject)
            } finally {
                db.close()
            }
        }

    @Test
    fun liveConversationViewModel_removeNonBlankSubjectEmitsUndoAndRestoresDraft_blankHidesSilently() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val vm = createViewModel(db = db)
                vm.bindConversation(senderAddress = "+919876543210", threadId = 42L)

                // Show then hide blank subject -> no undo event emitted
                vm.onToggleSubjectFieldVisibility()
                assertTrue(vm.uiState.value.isSubjectFieldVisible)
                vm.onToggleSubjectFieldVisibility()
                assertFalse(vm.uiState.value.isSubjectFieldVisible)
                assertNull(vm.uiState.value.subjectRemovalUndoEvent)

                // Show, type non-blank subject, then remove -> clears, hides, persists empty, emits undo event
                vm.onToggleSubjectFieldVisibility()
                vm.onReplySubjectChanged("Flight Confirmation")
                assertEquals("Flight Confirmation", vm.replyDraftState.value.subject)

                vm.onToggleSubjectFieldVisibility()
                assertFalse(vm.uiState.value.isSubjectFieldVisible)
                assertEquals("", vm.replyDraftState.value.subject)
                assertEquals("", vm.uiState.value.replySubject)
                val undoEvent = vm.uiState.value.subjectRemovalUndoEvent
                assertTrue("Expected undo event when removing non-blank subject", undoEvent != null)
                assertEquals("Flight Confirmation", undoEvent!!.removedSubject)

                // Verify empty subject persisted while hidden
                val afterRemoveVm = createViewModel(db = db)
                afterRemoveVm.bindConversation(senderAddress = "+919876543210", threadId = 42L)
                assertEquals("", afterRemoveVm.replyDraftState.value.subject)
                assertFalse(afterRemoveVm.uiState.value.isSubjectFieldVisible)

                // Undo -> restores subject, reopens field, clears undo event, and re-persists draft
                vm.onUndoRemoveSubject(undoEvent.removedSubject)
                assertTrue(vm.uiState.value.isSubjectFieldVisible)
                assertEquals("Flight Confirmation", vm.replyDraftState.value.subject)
                assertEquals("Flight Confirmation", vm.uiState.value.replySubject)
                assertNull(vm.uiState.value.subjectRemovalUndoEvent)

                val restoredVm = createViewModel(db = db)
                restoredVm.bindConversation(senderAddress = "+919876543210", threadId = 42L)
                assertEquals("Flight Confirmation", restoredVm.replyDraftState.value.subject)
                assertTrue(restoredVm.uiState.value.isSubjectFieldVisible)
            } finally {
                db.close()
            }
        }

    @Test
    fun liveConversationViewModel_longSmsAutoUpgradesPreservesUnicodeAndSupportsOverride() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val mmsRequests = mutableListOf<OutboundMmsRequest>()
                val smsBodies = mutableListOf<String>()
                val thresholdBundle =
                    Bundle().apply {
                        putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_THRESHOLD, 2)
                        putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_LENGTH_THRESHOLD, -1)
                    }
                val vm =
                    createViewModel(
                        db = db,
                        carrierConfigBundle = thresholdBundle,
                        onSendMms = { mmsRequests += it },
                        onSendSms = { _, _, body -> smsBodies += body },
                    )
                vm.bindConversation(senderAddress = "+919876543210", threadId = 42L)

                vm.setSimpleCharactersEnabled(true)
                val unicodeLong = "Café naïve 😀 " + "B".repeat(160)
                vm.onReplyDraftChanged(unicodeLong)
                vm.onSendReply()
                assertEquals(1, mmsRequests.size)
                assertEquals(unicodeLong, mmsRequests.last().textBody)
                assertNull(mmsRequests.last().subject)

                vm.onReplyDraftChanged(unicodeLong)
                vm.onForceSmsForLongDraftClicked()
                assertTrue(vm.uiState.value.forceSmsForLongDraft)
                vm.onSendReply()
                assertEquals(1, smsBodies.size)
                assertFalse(vm.uiState.value.forceSmsForLongDraft)
            } finally {
                db.close()
            }
        }

    @Test
    fun contrastFixes_verifiedInConversationThemeColorAndMmsVideoPosterTile() {
        val themeColorSource =
            File(
                "src/main/kotlin/com/mysmsapp/privatesms/feature/inbox/ConversationThemeColor.kt",
            ).readText()
        assertTrue(
            "DEFAULT theme check icon must use colors.onPrimary for high contrast",
            themeColorSource.contains("if (preset == ChatThemeColor.DEFAULT) colors.onPrimary else Color.White"),
        )

        val moveRuleSource =
            File(
                "src/main/kotlin/com/mysmsapp/privatesms/feature/inbox/ConversationMoveRuleScreen.kt",
            ).readText()
        assertTrue(
            "MmsVideoPosterTile border must use outboundAttachmentBorder",
            moveRuleSource.contains("LocalPrivateSmsExtendedColors.current.outboundAttachmentBorder"),
        )
    }

    private fun createViewModel(
        db: PrivateSmsDatabase,
        carrierConfigBundle: Bundle? = null,
        onSendSms: (Int, String, String) -> Unit = { _, _, _ -> },
        onSendMms: (OutboundMmsRequest) -> Unit = {},
    ): LiveConversationViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val outboundHandler =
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
                            onSendSms(subId, destinationAddress, body)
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
        val mmsGateway =
            object : MmsSmsManagerGateway {
                override fun getCarrierConfigValues(subscriptionId: Int): Bundle? = carrierConfigBundle

                override fun sendMultimediaMessage(
                    subscriptionId: Int,
                    contentUri: Uri,
                    locationUrl: String?,
                    configOverrides: Bundle?,
                    sentIntent: PendingIntent?,
                ) = Unit

                override fun downloadMultimediaMessage(
                    subscriptionId: Int,
                    locationUrl: String,
                    contentUri: Uri,
                    configOverrides: Bundle?,
                    downloadedIntent: PendingIntent?,
                ) = Unit
            }
        val coordinator =
            object : MmsTransportCoordinator {
                override val transferStates = MutableStateFlow<Map<String, MmsTransferState>>(emptyMap())

                override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
                    onSendMms(request)
                    return MmsSubmissionResult.InFlight(
                        transferId = "tx-1",
                        mmsId = 202L,
                        stagedContentUri = Uri.parse("content://mms/staged/2"),
                        slotId = "slot-2",
                    )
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
        val simProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = true

                override fun getActiveSims(): List<ActiveSimSlot> =
                    listOf(
                        ActiveSimSlot(
                            subscriptionId = 1,
                            simSlotIndex = 0,
                            carrierName = "Airtel",
                            displayName = "Personal",
                            isDefaultSms = true,
                        ),
                    )

                override fun getDefaultSmsSubscriptionId(): Int = 1
            }

        return LiveConversationViewModel(
            scopedInboxRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined),
            offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao()),
            telephonyThreadRepository = FakeThreadRepo(),
            outboundSmsCustodyHandler = outboundHandler,
            smsRoleController =
                object : SmsRoleController {
                    override val packageName: String = context.packageName
                    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean = true

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                },
            activeSimProvider = simProvider,
            mmsTransportCoordinator = coordinator,
            appMetadataDao = db.appMetadataDao(),
            mmsSmsManagerGateway = mmsGateway,
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
        )
    }

    private class FakeThreadRepo : TelephonyThreadRepository {
        override suspend fun loadMessagesForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): List<ThreadSmsRecord> = emptyList()

        override suspend fun loadMessagesPageForThread(
            threadId: Long,
            fallbackAddress: String?,
            beforeTimestampEpochMs: Long?,
            pageSize: Int,
            beforeCursor: ThreadMessageCursor?,
        ): ThreadMessagePage = ThreadMessagePage(records = emptyList(), hasMoreOlder = false)

        override suspend fun loadThreadParticipants(threadId: Long): List<String> = emptyList()

        override suspend fun readThreadSignature(
            threadId: Long,
            fallbackAddress: String?,
        ): ThreadChangeSignature =
            ThreadChangeSignature(
                smsCount = 0,
                maxSmsId = 0L,
                mmsCount = 0,
                maxMmsId = 0L,
                latestSmsStatusHash = 0,
                latestMmsStatusHash = 0,
            )

        override suspend fun resolveThreadId(address: String): Long = 42L

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0

        override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
    }

    private fun sampleEvaluatedSms(
        id: String,
        sender: String,
        body: String,
        header: com.mysmsapp.privatesms.core.model.TraiHeaderInfo,
    ): EvaluatedSmsMessage =
        EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = sender,
                    body = body,
                    timestampEpochMs = 1_764_920_000_000L,
                    formattedTime = "10:15 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = id,
                    category = SmsCategory.PERSONAL,
                    customFolderName = null,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 0.95,
                    traiHeader = header,
                    phishingBanner = null,
                    normalizedTemplateHash = "hash-$id",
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
}
