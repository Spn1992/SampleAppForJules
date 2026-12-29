package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.provider.Telephony
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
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
@Config(sdk = [34])
class MultiPinnedMessagesTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private lateinit var outboundHandler: OutboundSmsCustodyHandler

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

    @Suppress("LongMethod")
    @Test
    fun `pinning three messages stores all three, cycles newest-first, and unpins individually or all`() =
        runBlocking {
            val threadId = 88L
            val records =
                listOf(
                    sampleRecord(providerId = 101L, threadId = threadId, body = "Gate code 4829", ts = 1_766_000_100_000L),
                    sampleRecord(providerId = 102L, threadId = threadId, body = "Meeting at 221B Baker St", ts = 1_766_000_200_000L),
                    sampleRecord(providerId = 103L, threadId = threadId, body = "Parking pass QR", ts = 1_766_000_300_000L),
                )
            val vm = createViewModel(SimpleThreadFakeRepo(records))
            vm.bindConversation(senderAddress = "+919876543210", threadId = threadId)

            val m1 =
                vm.uiState.value.messages
                    .first { it.sms.messageId == "sms:101" }
            val m2 =
                vm.uiState.value.messages
                    .first { it.sms.messageId == "sms:102" }
            val m3 =
                vm.uiState.value.messages
                    .first { it.sms.messageId == "sms:103" }

            vm.togglePinMessage(m1)
            vm.togglePinMessage(m2)
            vm.togglePinMessage(m3)

            // All 3 rows persisted in Room and exposed newest-pinned-first in UI state.
            val dbPins = db.pinnedMessageDao().getPinnedMessages(threadId)
            assertEquals(listOf("sms:103", "sms:102", "sms:101"), dbPins.map { it.messageId })
            assertEquals(
                listOf("sms:103", "sms:102", "sms:101"),
                vm.uiState.value.pinnedMessages
                    .map { it.messageId },
            )
            assertEquals(0, vm.uiState.value.activePinnedMessageIndex)

            // Tapping the banner first jumps to the shown pin without advancing prematurely,
            // then subsequent taps advance 0 -> 1 -> 2 -> 0 while keeping banner and highlight synced.
            vm.jumpToPinnedMessage()
            assertEquals("sms:103", vm.uiState.value.highlightedMessageId)
            assertEquals(0, vm.uiState.value.activePinnedMessageIndex)

            vm.jumpToPinnedMessage()
            assertEquals("sms:102", vm.uiState.value.highlightedMessageId)
            assertEquals(1, vm.uiState.value.activePinnedMessageIndex)

            vm.jumpToPinnedMessage()
            assertEquals("sms:101", vm.uiState.value.highlightedMessageId)
            assertEquals(2, vm.uiState.value.activePinnedMessageIndex)

            vm.jumpToPinnedMessage()
            assertEquals("sms:103", vm.uiState.value.highlightedMessageId)
            assertEquals(0, vm.uiState.value.activePinnedMessageIndex)

            // Direct jump from sheet focuses target and marks it jumped so next banner tap advances.
            vm.jumpToPinnedMessage(messageId = "sms:102", cycleAfterJump = false)
            assertEquals("sms:102", vm.uiState.value.highlightedMessageId)
            assertEquals(1, vm.uiState.value.activePinnedMessageIndex)

            // Banner unpin immediately after jump removes the exact highlighted message (sms:102).
            vm.unpinMessage()
            assertEquals(listOf("sms:103", "sms:101"), db.pinnedMessageDao().getPinnedMessages(threadId).map { it.messageId })
            assertEquals(
                listOf("sms:103", "sms:101"),
                vm.uiState.value.pinnedMessages
                    .map { it.messageId },
            )

            // Unpinning all clears every pin and emits an Undo snapshot that restores original order & timestamps.
            val beforeUnpinAll = vm.uiState.value.pinnedMessages
            vm.unpinAllMessages()
            assertTrue(db.pinnedMessageDao().getPinnedMessages(threadId).isEmpty())
            assertTrue(
                vm.uiState.value.pinnedMessages
                    .isEmpty(),
            )
            val undoEvent = vm.uiState.value.bulkUnpinUndoEvent
            assertEquals(beforeUnpinAll, undoEvent?.removedPins)

            vm.onUndoUnpinAllMessages(undoEvent)
            assertEquals(
                beforeUnpinAll.map { it.messageId to it.pinnedAtEpochMillis },
                vm.uiState.value.pinnedMessages
                    .map { it.messageId to it.pinnedAtEpochMillis },
            )
            assertEquals(
                beforeUnpinAll.map { it.messageId to it.pinnedAtEpochMillis },
                db.pinnedMessageDao().getPinnedMessages(threadId).map { it.messageId to it.pinnedAtEpochMillis },
            )
        }

    @Test
    fun `banner shows count indicator, cycles on tap, and opens pinned messages sheet with jump and unpin`() {
        val harness = setMultiPinBannerAndSheetContent()

        composeRule.onNodeWithTag("conversation_pinned_banner_indicator", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_pinned_banner_label", useUnmergedTree = true).assertTextContains("1/3", substring = true)
        composeRule.onNodeWithTag("conversation_pinned_banner_preview", useUnmergedTree = true).assertTextContains("Parking pass QR")
        composeRule.onNodeWithTag("conversation_pinned_banner_list").assertIsDisplayed()

        composeRule.onNodeWithTag("conversation_pinned_banner_jump").performClick()
        assertEquals(listOf("sms:3"), harness.jumpedIds)
        composeRule.onNodeWithTag("conversation_pinned_banner_label", useUnmergedTree = true).assertTextContains("2/3", substring = true)
        composeRule
            .onNodeWithTag("conversation_pinned_banner_preview", useUnmergedTree = true)
            .assertTextContains("Meeting at 221B Baker St")

        composeRule.onNodeWithTag("conversation_pinned_banner_list").performClick()
        composeRule.onNodeWithTag("conversation_pinned_messages_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_pinned_sheet_item_sms:3").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_pinned_sheet_item_sms:2").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_pinned_sheet_item_sms:1").assertIsDisplayed()

        composeRule.onNodeWithTag("conversation_pinned_sheet_unpin_sms:2").performClick()
        assertEquals(listOf("sms:3", "sms:1"), harness.pins.map { it.messageId })

        composeRule.onNodeWithTag("conversation_pinned_sheet_item_sms:1").performClick()
        assertEquals(listOf("sms:3", "sms:1"), harness.jumpedIds)
        assertFalse(harness.showSheet)

        composeRule.onNodeWithTag("conversation_pinned_banner_list").performClick()
        composeRule.onNodeWithTag("conversation_pinned_sheet_unpin_all").performClick()
        composeRule.onNodeWithTag("conversation_pinned_unpin_all_confirm_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_pinned_unpin_all_cancel_button").performClick()
        assertEquals(listOf("sms:3", "sms:1"), harness.pins.map { it.messageId })

        composeRule.onNodeWithTag("conversation_pinned_sheet_unpin_all").performClick()
        composeRule.onNodeWithTag("conversation_pinned_unpin_all_confirm_button").performClick()
        assertTrue(harness.pins.isEmpty())
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h800dp-xxhdpi")
    fun `pinned messages sheet header reflows at 320dp and 200 percent font scale without clipping unpin all`() {
        var unpinAllClicked = false
        val pins =
            listOf(
                PinnedConversationMessageUiModel("sms:3", "Parking pass QR", 1_766_000_300_000L, true, 300L),
                PinnedConversationMessageUiModel("sms:2", "Meeting at 221B Baker St", 1_766_000_200_000L, true, 200L),
                PinnedConversationMessageUiModel("sms:1", "Gate code 4829", 1_766_000_100_000L, true, 100L),
            )
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    ConversationPinnedMessagesSheet(
                        pinnedMessages = pins,
                        activeIndex = 0,
                        onJumpToMessage = {},
                        onUnpinMessage = {},
                        onUnpinAll = { unpinAllClicked = true },
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val sheetBounds = composeRule.onNodeWithTag("conversation_pinned_messages_sheet").getUnclippedBoundsInRoot()
        val titleNode = composeRule.onNodeWithTag("conversation_pinned_sheet_title")
        val unpinAllNode = composeRule.onNodeWithTag("conversation_pinned_sheet_unpin_all")

        titleNode.assertIsDisplayed()
        unpinAllNode
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        val unpinAllBounds = unpinAllNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected Unpin all button to remain within 320dp sheet bounds without horizontal clipping",
            unpinAllBounds.right <= sheetBounds.right + 1.dp,
        )

        unpinAllNode.performClick()
        assertFalse(unpinAllClicked)
        composeRule.onNodeWithTag("conversation_pinned_unpin_all_confirm_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_pinned_unpin_all_confirm_button").performClick()
        assertTrue(unpinAllClicked)
    }

    private class MultiPinBannerHarness {
        var pins by mutableStateOf(
            listOf(
                PinnedConversationMessageUiModel("sms:3", "Parking pass QR", 1_766_000_300_000L, true, 300L),
                PinnedConversationMessageUiModel("sms:2", "Meeting at 221B Baker St", 1_766_000_200_000L, true, 200L),
                PinnedConversationMessageUiModel("sms:1", "Gate code 4829", 1_766_000_100_000L, true, 100L),
            ),
        )
        var activeIndex by mutableIntStateOf(0)
        var showSheet by mutableStateOf(false)
        val jumpedIds = mutableListOf<String>()
    }

    private fun setMultiPinBannerAndSheetContent(): MultiPinBannerHarness {
        val harness = MultiPinBannerHarness()
        composeRule.setContent {
            MySmsTheme {
                ConversationPinnedMessageBanner(
                    pinnedMessages = harness.pins,
                    activeIndex = harness.activeIndex,
                    onJumpClick = {
                        harness.jumpedIds += harness.pins[harness.activeIndex].messageId
                        harness.activeIndex = (harness.activeIndex + 1) % harness.pins.size
                    },
                    onUnpinClick = {
                        val targetId = harness.pins[harness.activeIndex].messageId
                        harness.pins = harness.pins.filterNot { it.messageId == targetId }
                        harness.activeIndex =
                            if (harness.pins.isEmpty()) 0 else harness.activeIndex.coerceIn(0, harness.pins.lastIndex)
                    },
                    onOpenListClick = { harness.showSheet = true },
                )
                if (harness.showSheet && harness.pins.isNotEmpty()) {
                    ConversationPinnedMessagesSheet(
                        pinnedMessages = harness.pins,
                        activeIndex = harness.activeIndex,
                        onJumpToMessage = { id ->
                            harness.jumpedIds += id
                            harness.showSheet = false
                        },
                        onUnpinMessage = { id ->
                            harness.pins = harness.pins.filterNot { it.messageId == id }
                            harness.activeIndex =
                                if (harness.pins.isEmpty()) 0 else harness.activeIndex.coerceIn(0, harness.pins.lastIndex)
                        },
                        onUnpinAll = {
                            harness.pins = emptyList()
                            harness.activeIndex = 0
                            harness.showSheet = false
                        },
                        onDismiss = { harness.showSheet = false },
                    )
                }
            }
        }
        return harness
    }

    private fun createViewModel(repo: TelephonyThreadRepository): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = scopedRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = repo,
            outboundSmsCustodyHandler = outboundHandler,
            ioDispatcher = Dispatchers.Unconfined,
            pinnedMessageDao = db.pinnedMessageDao(),
            threadSearchDebounceMs = 0L,
        )

    private fun sampleRecord(
        providerId: Long,
        threadId: Long,
        body: String,
        ts: Long,
    ): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = providerId,
            threadId = threadId,
            address = "+919876543210",
            body = body,
            timestampEpochMs = ts,
            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            subId = 1,
            isRead = true,
        )

    private class SimpleThreadFakeRepo(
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
