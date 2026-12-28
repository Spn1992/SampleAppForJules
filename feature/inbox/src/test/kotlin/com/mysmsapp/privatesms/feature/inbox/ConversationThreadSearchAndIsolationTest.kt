package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.provider.Telephony
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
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
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadChangeSignature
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
import org.junit.Assert.assertNull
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
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConversationThreadSearchAndIsolationTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val appContext = ApplicationProvider.getApplicationContext<Context>()
                val shadowPm = Shadows.shadowOf(appContext.packageManager)
                val info =
                    ActivityInfo().apply {
                        packageName = appContext.packageName
                        name = ComponentActivity::class.java.name
                    }
                shadowPm.addOrUpdateActivity(info)
                assertTrue(ComponentName(appContext, ComponentActivity::class.java).className.isNotEmpty())
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private lateinit var outboundHandler: OutboundSmsCustodyHandler

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao())
        outboundHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway =
                    object : SmsTransportGateway {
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
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `LiveConversationViewModel isolates reply typing preserves lookupKey and blocks group schedule`() =
        runBlocking {
            val fakeRepo = FakePagedTelephonyRepo()
            val contactsResolver =
                object : ContactsResolver {
                    override fun hasReadContactsPermission(): Boolean = true

                    override fun lookupByPhoneNumber(address: String): ContactSummary =
                        ContactSummary(
                            displayName = "Aarav Patel",
                            phoneNumber = address,
                            photoThumbnailUri = null,
                            lookupKey = "lookup-aarav-99",
                        )

                    override fun searchContacts(
                        query: String,
                        limit: Int,
                    ): List<ContactSummary> = emptyList()

                    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
                }
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = fakeRepo,
                    outboundSmsCustodyHandler = outboundHandler,
                    smsRoleController =
                        object : SmsRoleController {
                            override val packageName: String = "com.mysmsapp.privatesms"
                            override val sdkInt: Int = 34

                            override fun isSmsRoleAvailable(): Boolean = true

                            override fun isSmsRoleHeld(): Boolean = true

                            override fun isNotificationsPermissionGranted(): Boolean = true

                            override fun createRequestSmsRoleIntent(): Intent = Intent()

                            override fun createAppInfoSettingsIntent(): Intent = Intent()
                        },
                    contactsResolver = contactsResolver,
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                    threadSearchDebounceMs = 0L,
                    defaultDispatcher = Dispatchers.Unconfined,
                )

            vm.bindConversation(senderAddress = "+919820144120", threadId = 10L)
            assertEquals("lookup-aarav-99", vm.uiState.value.contactLookupKey)
            val loadCountAfterBind = fakeRepo.loadPageCalls
            val uiBeforeTyping = vm.uiState.value

            vm.onReplyDraftChanged("H")
            vm.onReplyDraftChanged("He")
            vm.onReplyDraftChanged("Hello")
            assertEquals("Hello", vm.replyDraftState.value.draft)
            assertTrue(vm.replyDraftState.value.isDraftSaved)
            assertEquals(uiBeforeTyping, vm.uiState.value)
            assertEquals(loadCountAfterBind, fakeRepo.loadPageCalls)

            // Search in thread
            vm.openThreadSearch()
            vm.onThreadSearchQueryChange("invoice")
            assertEquals(listOf("sms:1", "sms:3"), vm.uiState.value.threadSearchMatchIds)
            assertEquals(1, vm.uiState.value.activeThreadSearchMatchIndex)
            assertEquals("sms:3", vm.uiState.value.highlightedMessageId)

            vm.navigateToPreviousThreadMatch()
            assertEquals(0, vm.uiState.value.activeThreadSearchMatchIndex)
            assertEquals("sms:1", vm.uiState.value.highlightedMessageId)

            vm.navigateToNextThreadMatch()
            assertEquals(1, vm.uiState.value.activeThreadSearchMatchIndex)
            assertEquals("sms:3", vm.uiState.value.highlightedMessageId)

            vm.closeThreadSearch()
            assertFalse(vm.uiState.value.isThreadSearchOpen)
            assertEquals("", vm.uiState.value.threadSearchQuery)
            assertNull(vm.uiState.value.highlightedMessageId)

            // Group MMS thread now allows opening the schedule sheet (and reaches scheduler check on confirm)
            fakeRepo.groupParticipants = listOf("+919820111111", "+919820222222")
            vm.bindConversation(senderAddress = "+919820111111", threadId = 99L)
            assertTrue(vm.uiState.value.isGroupMmsThread)
            vm.onReplyDraftChanged("Scheduled group reply")
            vm.onOpenScheduleSheet(nowEpochMillis = 1_700_000_000_000L)
            assertTrue(vm.uiState.value.showScheduleSheet)
            vm.onConfirmScheduleReply(nowEpochMillis = 1_700_000_000_000L)
            val afterConfirm = vm.uiState.value
            assertEquals("Message scheduling isn't available right now.", afterConfirm.mmsStatusMessage)
            assertFalse(afterConfirm.showScheduleSheet)
        }

    @Test
    fun `in-conversation search bar updates match counter navigates matches and closes cleanly`() {
        val messages =
            listOf(
                sampleEvaluated("m1", "First invoice due tomorrow"),
                sampleEvaluated("m2", "Lunch at 1pm"),
                sampleEvaluated("m3", "Second invoice paid"),
            )
        val uiState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144510"),
                messages = messages,
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(state = uiState)
                }
            }
        }

        composeRule.onNodeWithTag("conversation_search_button").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("conversation_thread_search_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_thread_search_input").performTextInput("invoice")
        composeRule.onNodeWithText("2 / 2").assertIsDisplayed()

        composeRule.onNodeWithTag("conversation_thread_search_prev").performClick()
        composeRule.onNodeWithText("1 / 2").assertIsDisplayed()

        composeRule.onNodeWithTag("conversation_thread_search_next").performClick()
        composeRule.onNodeWithText("2 / 2").assertIsDisplayed()

        composeRule.onNodeWithTag("conversation_thread_search_close").performClick()
        composeRule.onNodeWithTag("conversation_search_button").assertIsDisplayed()
    }

    @Test
    fun `in-conversation search bar focuses input on mount supports IME Search and exposes spoken live counter`() {
        val messages =
            listOf(
                sampleEvaluated("m1", "First invoice due tomorrow"),
                sampleEvaluated("m2", "Second invoice pending"),
                sampleEvaluated("m3", "Third invoice paid"),
            )
        val uiState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144510"),
                messages = messages,
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(state = uiState)
                }
            }
        }

        // WCAG 2.2 SC 2.4.3: Opening thread search focuses the search field immediately
        composeRule.onNodeWithTag("conversation_search_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_thread_search_input").assertIsDisplayed().assertIsFocused()

        // Type query and verify polite live-region counter exposes spoken contentDescription
        composeRule.onNodeWithTag("conversation_thread_search_input").performTextInput("invoice")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("conversation_thread_search_counter")
            .assertIsDisplayed()
            .assertTextEquals("3 / 3")
            .assertContentDescriptionEquals("Match 3 of 3")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        // WCAG 2.2 SC 2.1.1: IME Search advances to next match (wraps 3/3 -> 1/3)
        composeRule.onNodeWithTag("conversation_thread_search_input").performImeAction()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("conversation_thread_search_counter")
            .assertTextEquals("1 / 3")
            .assertContentDescriptionEquals("Match 1 of 3")

        // Zero matches exposes "No matches" and IME Search is a safe no-op
        composeRule.onNodeWithTag("conversation_thread_search_input").performTextClearance()
        composeRule.onNodeWithTag("conversation_thread_search_input").performTextInput("nomatchxyz")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("conversation_thread_search_counter")
            .assertIsDisplayed()
            .assertTextEquals("0 / 0")
            .assertContentDescriptionEquals("No matches")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule.onNodeWithTag("conversation_thread_search_input").performImeAction()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("conversation_thread_search_counter")
            .assertTextEquals("0 / 0")
            .assertContentDescriptionEquals("No matches")
    }

    @Test
    fun `rememberThreadSearchScreenController skips computeThreadSearchHits when useExternal is true`() {
        val messages = listOf(sampleEvaluated("m1", "First invoice due tomorrow"), sampleEvaluated("m2", "Lunch at 1pm"))
        val externalResults =
            listOf(ThreadSearchResultItem(messageId = "m1", timestampEpochMs = 1_700_000_000_000L, snippet = "First invoice due tomorrow"))
        var computeCalls = 0
        var populatedController: ThreadSearchScreenController? = null
        var emptyController: ThreadSearchScreenController? = null

        composeRule.setContent {
            populatedController =
                rememberTestThreadSearchController(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+919820144510"),
                            messages = messages,
                            selectedMessageId = null,
                            isThreadSearchOpen = true,
                            threadSearchQuery = "invoice",
                            threadSearchMatchIds = listOf("m1"),
                            threadSearchResults = externalResults,
                            activeThreadSearchMatchIndex = 0,
                        ),
                    useExternal = true,
                    onCompute = { computeCalls++ },
                )
            emptyController =
                rememberTestThreadSearchController(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+919820144510"),
                            messages = messages,
                            selectedMessageId = null,
                            isThreadSearchOpen = true,
                            threadSearchQuery = "invoice",
                            threadSearchMatchIds = emptyList(),
                            threadSearchResults = emptyList(),
                            activeThreadSearchMatchIndex = -1,
                        ),
                    useExternal = true,
                    onCompute = { computeCalls++ },
                )
        }
        composeRule.waitForIdle()

        assertEquals(0, computeCalls)
        assertEquals(externalResults, populatedController?.results)
        assertTrue(emptyController?.results?.isEmpty() == true)
    }

    @Test
    fun `rememberThreadSearchScreenController preserves legacy external fallback and local-only search`() {
        val messages =
            listOf(
                sampleEvaluated("m1", "First invoice due tomorrow"),
                sampleEvaluated("m2", "Lunch at 1pm"),
                sampleEvaluated("m3", "Second invoice paid"),
            )
        var legacyComputeCalls = 0
        var legacyController: ThreadSearchScreenController? = null
        var localComputeCalls = 0
        var localController: ThreadSearchScreenController? = null

        composeRule.setContent {
            legacyController =
                rememberTestThreadSearchController(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+919820144510"),
                            messages = messages,
                            selectedMessageId = null,
                            isThreadSearchOpen = true,
                            threadSearchQuery = "invoice",
                            threadSearchMatchIds = listOf("m1", "m3"),
                            threadSearchResults = emptyList(),
                            activeThreadSearchMatchIndex = 1,
                        ),
                    useExternal = true,
                    onCompute = { legacyComputeCalls++ },
                )
            localController =
                rememberTestThreadSearchController(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+919820144510"),
                            messages = messages,
                            selectedMessageId = null,
                        ),
                    useExternal = false,
                    onCompute = { localComputeCalls++ },
                )
        }
        composeRule.waitForIdle()

        assertEquals(1, legacyComputeCalls)
        assertEquals(listOf("m1", "m3"), legacyController?.results?.map { it.messageId })
        assertEquals(0, localComputeCalls)

        composeRule.runOnIdle {
            localController?.onOpen?.invoke()
            localController?.onQueryChange?.invoke("invoice")
        }
        composeRule.waitForIdle()
        assertTrue(localComputeCalls >= 1)
        assertEquals(listOf("m1", "m3"), localController?.results?.map { it.messageId })
    }

    @androidx.compose.runtime.Composable
    private fun rememberTestThreadSearchController(
        state: ConversationMoveUiState,
        useExternal: Boolean,
        onCompute: () -> Unit,
    ): ThreadSearchScreenController =
        rememberThreadSearchScreenController(
            state = state,
            onOpenThreadSearch = if (useExternal) ({}) else null,
            onCloseThreadSearch = if (useExternal) ({}) else null,
            onThreadSearchQueryChange = if (useExternal) ({}) else null,
            onNavigateToPreviousThreadMatch = if (useExternal) ({}) else null,
            onNavigateToNextThreadMatch = if (useExternal) ({}) else null,
            onIncrementHighlightJumpNonce = {},
            computeHits = { msgs, q, outbound, bounds ->
                onCompute()
                computeThreadSearchHits(msgs, q, outbound, bounds)
            },
        )

    @Test
    fun `typing in ConversationReplyBar via replyDraftStateFlow does not recompose screen root`() {
        val draftFlow = MutableStateFlow(ConversationReplyDraftState())
        val uiState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144510"),
                messages = listOf(sampleEvaluated("m1", "Hello")),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
            )
        var screenRootCompositions = 0

        composeRule.setContent {
            MySmsTheme {
                screenRootCompositions++
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(
                        state = uiState,
                        replyDraftStateFlow = draftFlow,
                        onReplyDraftChanged = { next ->
                            draftFlow.value = ConversationReplyDraftState(draft = next, isDraftSaved = false)
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()
        val initialCompositions = screenRootCompositions

        composeRule.onNodeWithTag("conversation_reply_input").performTextInput("Hello world")
        composeRule.waitForIdle()

        assertEquals("Hello world", draftFlow.value.draft)
        assertEquals(initialCompositions, screenRootCompositions)
    }

    @Test
    fun `LiveConversationViewModel persists pinned message across recreation and clears on delete`() =
        runBlocking {
            val pagedRepo = createMultiPagePinnedRepo()
            val vm1 = createPinnedTestViewModel(pagedRepo)
            vm1.bindConversation(senderAddress = "+919820144120", threadId = 10L)

            val dao = db.pinnedMessageDao()
            val messages = vm1.uiState.value.messages
            val msg201 = messages.first { it.sms.messageId == "sms:201" }
            val msg202 = messages.first { it.sms.messageId == "sms:202" }

            // Pin first message, then stack second message newest-first in the same thread
            vm1.togglePinMessage(msg201)
            assertEquals(
                "sms:201",
                vm1.uiState.value.pinnedMessage
                    ?.messageId,
            )
            vm1.togglePinMessage(msg202)
            val stackedState = vm1.uiState.value
            assertEquals("sms:202", stackedState.pinnedMessage?.messageId)
            assertEquals(listOf("sms:202", "sms:201"), stackedState.pinnedMessages.map { it.messageId })
            assertEquals("sms:202", dao.getPinnedMessage(10L)?.messageId)
            assertEquals(listOf("sms:202", "sms:201"), dao.getPinnedMessages(10L).map { it.messageId })

            // Recreate ViewModel and confirm stacked pins persist newest-first from Room
            val vm2 = createPinnedTestViewModel(pagedRepo)
            vm2.bindConversation(senderAddress = "+919820144120", threadId = 10L)
            val reboundState = vm2.uiState.value
            assertEquals("sms:202", reboundState.pinnedMessage?.messageId)
            assertEquals(listOf("sms:202", "sms:201"), reboundState.pinnedMessages.map { it.messageId })

            // Deleting the newest pinned message promotes the earlier pin in state and Room
            vm2.toggleMessageSelection("sms:202")
            vm2.deleteSelectedMessages()
            val promotedState = vm2.uiState.value
            assertEquals("sms:201", promotedState.pinnedMessage?.messageId)
            assertEquals(listOf("sms:201"), promotedState.pinnedMessages.map { it.messageId })
            assertEquals("sms:201", dao.getPinnedMessage(10L)?.messageId)
            assertEquals(listOf("sms:201"), dao.getPinnedMessages(10L).map { it.messageId })

            // Deleting the remaining pinned message clears pins from state and Room
            vm2.toggleMessageSelection("sms:201")
            vm2.deleteSelectedMessages()
            val clearedState = vm2.uiState.value
            assertNull(clearedState.pinnedMessage)
            assertTrue(clearedState.pinnedMessages.isEmpty())
            assertNull(dao.getPinnedMessage(10L))
            assertTrue(dao.getPinnedMessages(10L).isEmpty())
        }

    @Test
    fun `LiveConversationViewModel jumpToPinnedMessage paginates older unloaded page and highlights target`() =
        runBlocking {
            val pagedRepo = createMultiPagePinnedRepo()
            val olderTimestamp =
                LocalDate
                    .of(2026, 2, 10)
                    .atTime(9, 0)
                    .toInstant(ZoneOffset.UTC)
                    .toEpochMilli()
            db.pinnedMessageDao().pinMessage(
                com.mysmsapp.privatesms.core.database.PinnedMessageEntity(
                    threadId = 10L,
                    messageId = "sms:101",
                    previewText = "Old gate code 5511",
                    messageTimestampEpochMillis = olderTimestamp,
                    pinnedAtEpochMillis = 1_820_000_000_000L,
                ),
            )
            val vm = createPinnedTestViewModel(pagedRepo)
            vm.bindConversation(senderAddress = "+919820144120", threadId = 10L)
            assertEquals(
                "sms:101",
                vm.uiState.value.pinnedMessage
                    ?.messageId,
            )
            assertFalse(
                vm.uiState.value.messages
                    .any { it.sms.messageId == "sms:101" },
            )

            vm.jumpToPinnedMessage()
            assertTrue(
                vm.uiState.value.messages
                    .any { it.sms.messageId == "sms:101" },
            )
            assertEquals("sms:101", vm.uiState.value.highlightedMessageId)
        }

    private fun createPinnedTestViewModel(pagedRepo: TelephonyThreadRepository): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = scopedRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = pagedRepo,
            outboundSmsCustodyHandler = outboundHandler,
            ioDispatcher = Dispatchers.Unconfined,
            pinnedMessageDao = db.pinnedMessageDao(),
        )

    private fun createMultiPagePinnedRepo(): FakeMultiPageTelephonyRepo {
        val zone = ZoneOffset.UTC
        val olderDay = LocalDate.of(2026, 2, 10)
        val newerDay = LocalDate.of(2026, 3, 20)
        val olderRecords =
            listOf(
                ThreadSmsRecord(
                    providerId = 101L,
                    threadId = 10L,
                    address = "+919820144120",
                    body = "Old gate code 5511",
                    timestampEpochMs = olderDay.atTime(9, 0).toInstant(zone).toEpochMilli(),
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                ),
            )
        val newerRecords =
            listOf(
                ThreadSmsRecord(
                    providerId = 201L,
                    threadId = 10L,
                    address = "+919820144120",
                    body = "Current delivery address 42 Park Ave",
                    timestampEpochMs = newerDay.atTime(10, 0).toInstant(zone).toEpochMilli(),
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                ),
                ThreadSmsRecord(
                    providerId = 202L,
                    threadId = 10L,
                    address = "+919820144120",
                    body = "Latest ping",
                    timestampEpochMs = newerDay.atTime(11, 0).toInstant(zone).toEpochMilli(),
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                ),
            )
        return FakeMultiPageTelephonyRepo(newerPage = newerRecords, olderPage = olderRecords)
    }

    @Test
    fun `LiveConversationViewModel jumpToDateEpochDay paginates older pages and handles empty future date`() =
        runBlocking {
            val zone = ZoneOffset.UTC
            val janDay = LocalDate.of(2026, 1, 15)
            val marDay = LocalDate.of(2026, 3, 20)
            val olderRecords =
                listOf(
                    ThreadSmsRecord(
                        providerId = 301L,
                        threadId = 10L,
                        address = "+919820144120",
                        body = "January payment receipt",
                        timestampEpochMs = janDay.atTime(8, 30).toInstant(zone).toEpochMilli(),
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                    ),
                )
            val newerRecords =
                listOf(
                    ThreadSmsRecord(
                        providerId = 302L,
                        threadId = 10L,
                        address = "+919820144120",
                        body = "March update",
                        timestampEpochMs = marDay.atTime(12, 0).toInstant(zone).toEpochMilli(),
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                    ),
                )
            val pagedRepo = FakeMultiPageTelephonyRepo(newerPage = newerRecords, olderPage = olderRecords)
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = pagedRepo,
                    outboundSmsCustodyHandler = outboundHandler,
                    ioDispatcher = Dispatchers.Unconfined,
                    pinnedMessageDao = db.pinnedMessageDao(),
                )
            vm.bindConversation(senderAddress = "+919820144120", threadId = 10L)
            assertEquals(1, vm.uiState.value.messages.size)

            // Jump to January date -> paginates older page and highlights sms:301
            vm.jumpToDateEpochDay(janDay.toEpochDay(), zoneId = zone)
            assertEquals("sms:301", vm.uiState.value.highlightedMessageId)
            assertNull(vm.uiState.value.dateJumpStatusMessage)

            // Jump to a future date after all messages -> surfaces polite status banner text
            vm.jumpToDateEpochDay(LocalDate.of(2026, 12, 25).toEpochDay(), zoneId = zone)
            assertTrue(
                vm.uiState.value.dateJumpStatusMessage
                    ?.isNotBlank() == true,
            )
        }

    private fun sampleEvaluated(
        id: String,
        body: String,
    ): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse("+919820144510")
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = "+919820144510",
                    body = body,
                    timestampEpochMs = 1_700_000_000_000L,
                    formattedTime = "10:15 AM",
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
                    normalizedTemplateHash = "tpl-$id",
                    winningRuleId = "rule-personal",
                    rulePackVersion = "1.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Personal conversation.",
                            traiPriorWeight = 0.0,
                            winningRuleId = "rule-personal",
                            winningSignalSummary = "Personal message.",
                            compactCardSummary = "Personal message",
                            passbookNote = "Not a financial transaction.",
                        ),
                ),
            financialTransaction = null,
        )
    }

    private class FakePagedTelephonyRepo : TelephonyThreadRepository {
        var loadPageCalls = 0
        var groupParticipants: List<String> = emptyList()
        private val drafts = HashMap<Long, String>()

        private val defaultRecords =
            listOf(
                ThreadSmsRecord(
                    providerId = 1L,
                    threadId = 10L,
                    address = "+919820144120",
                    body = "Invoice #101 ready",
                    timestampEpochMs = 1_700_000_001_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                ),
                ThreadSmsRecord(
                    providerId = 2L,
                    threadId = 10L,
                    address = "+919820144120",
                    body = "Thanks!",
                    timestampEpochMs = 1_700_000_002_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_SENT,
                    subId = 1,
                    isRead = true,
                ),
                ThreadSmsRecord(
                    providerId = 3L,
                    threadId = 10L,
                    address = "+919820144120",
                    body = "Invoice #102 paid",
                    timestampEpochMs = 1_700_000_003_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                ),
            )

        override suspend fun loadMessagesForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): List<ThreadSmsRecord> = defaultRecords

        override suspend fun loadMessagesPageForThread(
            threadId: Long,
            fallbackAddress: String?,
            beforeTimestampEpochMs: Long?,
            pageSize: Int,
            beforeCursor: ThreadMessageCursor?,
        ): ThreadMessagePage {
            loadPageCalls++
            return ThreadMessagePage(records = defaultRecords, hasMoreOlder = false)
        }

        override suspend fun loadThreadParticipants(threadId: Long): List<String> = groupParticipants

        override suspend fun readThreadSignature(
            threadId: Long,
            fallbackAddress: String?,
        ): ThreadChangeSignature =
            ThreadChangeSignature(
                smsCount = 3,
                maxSmsId = 3L,
                mmsCount = 0,
                maxMmsId = 0L,
                latestSmsStatusHash = 0,
                latestMmsStatusHash = 0,
            )

        override suspend fun resolveThreadId(address: String): Long = 10L

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0

        override suspend fun loadDraftForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): String? = drafts[threadId]

        override suspend fun saveDraft(
            threadId: Long,
            address: String,
            body: String,
        ): Boolean {
            drafts[threadId] = body
            return true
        }

        override suspend fun clearDraft(
            threadId: Long,
            fallbackAddress: String?,
        ): Int {
            drafts.remove(threadId)
            return 1
        }

        override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
    }

    private class FakeMultiPageTelephonyRepo(
        private val newerPage: List<ThreadSmsRecord>,
        private val olderPage: List<ThreadSmsRecord>,
    ) : TelephonyThreadRepository {
        override suspend fun loadMessagesForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): List<ThreadSmsRecord> = olderPage + newerPage

        override suspend fun loadMessagesPageForThread(
            threadId: Long,
            fallbackAddress: String?,
            beforeTimestampEpochMs: Long?,
            pageSize: Int,
            beforeCursor: ThreadMessageCursor?,
        ): ThreadMessagePage =
            if (beforeTimestampEpochMs == null && beforeCursor == null) {
                ThreadMessagePage(records = newerPage, hasMoreOlder = olderPage.isNotEmpty())
            } else {
                ThreadMessagePage(records = olderPage, hasMoreOlder = false)
            }

        override suspend fun loadThreadParticipants(threadId: Long): List<String> = emptyList()

        override suspend fun readThreadSignature(
            threadId: Long,
            fallbackAddress: String?,
        ): ThreadChangeSignature =
            ThreadChangeSignature(
                smsCount = newerPage.size + olderPage.size,
                maxSmsId = (newerPage + olderPage).maxOfOrNull { it.providerId } ?: 0L,
                mmsCount = 0,
                maxMmsId = 0L,
                latestSmsStatusHash = 0,
                latestMmsStatusHash = 0,
            )

        override suspend fun resolveThreadId(address: String): Long = 10L

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0

        override suspend fun loadDraftForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): String? = null

        override suspend fun saveDraft(
            threadId: Long,
            address: String,
            body: String,
        ): Boolean = true

        override suspend fun clearDraft(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0

        override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
    }
}
