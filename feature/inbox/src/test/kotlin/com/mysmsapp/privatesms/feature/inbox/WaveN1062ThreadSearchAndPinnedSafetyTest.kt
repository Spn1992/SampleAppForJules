package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.provider.Telephony
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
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
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN1062ThreadSearchAndPinnedSafetyTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private lateinit var outboundHandler: OutboundSmsCustodyHandler

    private val sampleMessages =
        listOf(
            evaluatedMessage("sms:1", "Gate code 4829", 1_766_000_100_000L),
            evaluatedMessage("sms:2", "Meeting at 221B Baker St", 1_766_000_200_000L),
            evaluatedMessage("sms:3", "Parking pass QR", 1_766_000_300_000L),
        )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao())
        outboundHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway = NoOpSmsTransportGateway,
                notificationDispatcher = NoOpSmsNotificationDispatcher,
                backgroundInboxSorter = NoOpBackgroundInboxSorter,
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun viewModel_clearThreadSearchFilters_preservesQueryResetsFiltersAndNoOpsWhenInactive() =
        runBlocking {
            val records =
                listOf(
                    ThreadSmsRecord(
                        providerId = 1L,
                        threadId = 42L,
                        address = "+919876543210",
                        body = "Invoice 9001 confirmed",
                        timestampEpochMs = 1_766_000_100_000L,
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                    ),
                )
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = FakeThreadRepo(records),
                    outboundSmsCustodyHandler = outboundHandler,
                    ioDispatcher = Dispatchers.Unconfined,
                    defaultDispatcher = Dispatchers.Unconfined,
                    pinnedMessageDao = db.pinnedMessageDao(),
                    threadSearchDebounceMs = 0L,
                )
            vm.bindConversation(senderAddress = "+919876543210", threadId = 42L)
            vm.openThreadSearch()
            vm.onThreadSearchQueryChange("Invoice")
            assertEquals(listOf("sms:1"), vm.uiState.value.threadSearchMatchIds)

            // No-op when no filters are active.
            vm.clearThreadSearchFilters()
            assertEquals(ThreadSearchFilterState(), vm.uiState.value.threadSearchFilter)
            assertEquals("Invoice", vm.uiState.value.threadSearchQuery)

            // Apply sender + custom date bounds that yield zero matches.
            vm.onThreadSearchSenderFilterChange(ThreadSearchSenderFilter.FromMe)
            vm.onApplyThreadSearchCustomDateRange(1_700_000_000_000L, 1_700_100_000_000L)
            assertTrue(vm.uiState.value.threadSearchFilter.hasActiveFilters)
            assertTrue(
                vm.uiState.value.threadSearchResults
                    .isEmpty(),
            )

            // Clear filters via actionBridge preserves query, resets filter state, and restores match.
            vm.uiState.value.actionBridge
                ?.onClearThreadSearchFilters
                ?.invoke()
            assertEquals("Invoice", vm.uiState.value.threadSearchQuery)
            assertEquals(ThreadSearchFilterState(), vm.uiState.value.threadSearchFilter)
            assertFalse(vm.uiState.value.threadSearchFilter.hasActiveFilters)
            assertEquals(listOf("sms:1"), vm.uiState.value.threadSearchMatchIds)
        }

    @Suppress("LongMethod")
    @Test
    fun conversationMoveRuleScreen_clearFiltersButtonRendersAndClearsInBridgeMode() {
        var clearedCount = 0
        val uiStateHolder = mutableStateOf<ConversationMoveUiState?>(null)
        val initialState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919876543210"),
                messages = sampleMessages,
                selectedMessageId = null,
                isThreadSearchOpen = true,
                isThreadSearchListView = true,
                threadSearchQuery = "Gate",
                threadSearchFilter = ThreadSearchFilterState(senderFilter = ThreadSearchSenderFilter.FromMe),
                threadSearchResults = emptyList(),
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
                        onToggleThreadSearchListView = {},
                        onSelectThreadSearchSenderFilter = {},
                        onClearThreadSearchFilters = {
                            clearedCount += 1
                            val current = requireNotNull(uiStateHolder.value)
                            uiStateHolder.value =
                                current.copy(
                                    threadSearchFilter = ThreadSearchFilterState(),
                                    threadSearchResults =
                                        listOf(
                                            ThreadSearchResultItem(
                                                messageId = "sms:1",
                                                timestampEpochMs = 1_766_000_100_000L,
                                                snippet = "Gate code 4829",
                                                senderAddress = "+919876543210",
                                                isOutbound = false,
                                            ),
                                        ),
                                )
                        },
                    ),
            )
        uiStateHolder.value = initialState

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = requireNotNull(uiStateHolder.value))
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("conversation_thread_search_clear_filters")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, clearedCount)
        composeRule.onNodeWithTag("conversation_thread_search_results_list").assertIsDisplayed()
    }

    @Test
    fun conversationMoveRuleScreen_clearFiltersButtonClearsLocalControllerFilters() {
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+919876543210"),
                            messages = sampleMessages,
                            selectedMessageId = null,
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_search_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_thread_search_list_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_thread_search_sender_me").performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("conversation_thread_search_clear_filters")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_thread_search_clear_filters").assertDoesNotExist()
    }

    @Test
    fun conversationMoveRuleScreen_localPinnedBannerSyncAndBulkUnpinUndoRestore() {
        val pins =
            listOf(
                PinnedConversationMessageUiModel("sms:3", "Parking pass QR", 1_766_000_300_000L, true, 300L),
                PinnedConversationMessageUiModel("sms:2", "Meeting at 221B Baker St", 1_766_000_200_000L, true, 200L),
            )
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+919876543210"),
                            messages = sampleMessages,
                            selectedMessageId = null,
                            pinnedMessages = pins,
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        // First banner tap keeps banner on 1/2 (Parking pass QR).
        composeRule.onNodeWithTag("conversation_pinned_banner_jump").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_pinned_banner_label", useUnmergedTree = true).assertTextContains("1/2", substring = true)
        composeRule
            .onNodeWithTag("conversation_pinned_banner_preview", useUnmergedTree = true)
            .assertTextContains("Parking pass QR")

        // Second banner tap advances banner to 2/2 (Meeting at 221B Baker St).
        composeRule.onNodeWithTag("conversation_pinned_banner_jump").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_pinned_banner_label", useUnmergedTree = true).assertTextContains("2/2", substring = true)
        composeRule
            .onNodeWithTag("conversation_pinned_banner_preview", useUnmergedTree = true)
            .assertTextContains("Meeting at 221B Baker St")

        // Open pinned sheet -> Unpin all -> confirm dialog -> Undo snackbar restores both pins.
        composeRule.onNodeWithTag("conversation_pinned_banner_list").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_pinned_sheet_unpin_all").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_pinned_unpin_all_confirm_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_pinned_unpin_all_confirm_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_pinned_banner").assertDoesNotExist()
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_pinned_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_pinned_banner_label", useUnmergedTree = true).assertTextContains("2/2", substring = true)
        composeRule
            .onNodeWithTag("conversation_pinned_banner_preview", useUnmergedTree = true)
            .assertTextContains("Meeting at 221B Baker St")
    }

    private fun evaluatedMessage(
        id: String,
        body: String,
        timestampMs: Long,
    ): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse("+919876543210")
        val sms =
            IncomingSms(
                messageId = id,
                sender = "+919876543210",
                body = body,
                timestampEpochMs = timestampMs,
                formattedTime = "10:15 AM",
            )
        val decision =
            ClassificationDecision(
                messageId = sms.messageId,
                category = SmsCategory.PERSONAL,
                labels = emptySet(),
                transactionScore = 0.0,
                promotionScore = 0.0,
                confidence = 0.9,
                traiHeader = header,
                normalizedTemplateHash = "tpl-personal-1",
                winningRuleId = "rule-personal",
                rulePackVersion = "1.0",
                whyIsThisHere =
                    WhyIsThisHereInfo(
                        traiSuffix = header.suffix,
                        traiSignalSummary = "Personal phone number.",
                        traiPriorWeight = 0.0,
                        winningRuleId = "rule-personal",
                        winningSignalSummary = "Personal message.",
                        compactCardSummary = "Personal contact",
                        passbookNote = "",
                    ),
            )
        return EvaluatedSmsMessage(sms = sms, decision = decision, financialTransaction = null)
    }

    private class FakeThreadRepo(
        private val records: List<ThreadSmsRecord>,
    ) : TelephonyThreadRepository {
        override suspend fun resolveThreadId(address: String): Long = records.firstOrNull()?.threadId ?: 1L

        override suspend fun loadMessagesForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): List<ThreadSmsRecord> = records

        override suspend fun loadMessagesPageForThread(
            threadId: Long,
            fallbackAddress: String?,
            beforeTimestampEpochMs: Long?,
            pageSize: Int,
            beforeCursor: ThreadMessageCursor?,
        ): ThreadMessagePage = ThreadMessagePage(records = records, hasMoreOlder = false)

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0

        override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
    }

    private object NoOpSmsTransportGateway : SmsTransportGateway {
        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) = Unit

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    private object NoOpSmsNotificationDispatcher : SmsNotificationDispatcher {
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

    private object NoOpBackgroundInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
    }
}
