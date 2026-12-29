package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.provider.Telephony
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1041InChatArchiveActionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun viewModel_toggleBoundThreadArchive_archivesPersistsRefreshesAndUnarchivesIncludingLegacyKey() =
        runTest {
            val unconfined = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(unconfined)
            try {
                var refreshCount = 0
                val viewModel = createTestConversationViewModel(unconfined) { refreshCount += 1 }

                viewModel.bindConversation(senderAddress = "+1-555-888-0101", threadId = 101L)
                assertFalse(viewModel.uiState.value.isChatArchived)

                val archiveResult = viewModel.toggleBoundThreadArchive(nowMillis = 1_796_000_000_000L)
                assertEquals(
                    ToggleThreadArchiveResult.Archived(threadId = 101L, senderAddress = "+1-555-888-0101"),
                    archiveResult,
                )
                assertTrue(viewModel.uiState.value.isChatArchived)
                assertTrue(db.threadTriageStateDao().getByThreadKey("thread:101")?.isArchived == true)
                assertEquals(1, refreshCount)

                // Also seed a legacy sender-key row to verify unarchive clears all candidate keys
                db.threadTriageStateDao().upsert(
                    ThreadTriageStateEntity(
                        threadKey = "sender:5558880101",
                        isArchived = true,
                        updatedAtMillis = 1_796_000_000_000L,
                    ),
                )

                val unarchiveResult = viewModel.toggleBoundThreadArchive(nowMillis = 1_796_000_005_000L)
                assertEquals(
                    ToggleThreadArchiveResult.Unarchived(threadId = 101L, senderAddress = "+1-555-888-0101"),
                    unarchiveResult,
                )
                assertFalse(viewModel.uiState.value.isChatArchived)
                assertFalse(db.threadTriageStateDao().getByThreadKey("thread:101")?.isArchived == true)
                assertFalse(db.threadTriageStateDao().getByThreadKey("sender:5558880101")?.isArchived == true)
                assertEquals(2, refreshCount)
            } finally {
                Dispatchers.resetMain()
            }
        }

    private fun createTestConversationViewModel(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        onRefreshInbox: () -> Unit,
    ): LiveConversationViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scopedRepo = ScopedInboxRepository(db, ioDispatcher = dispatcher)
        val telephonyRepo =
            FakeInMemoryTelephonyThreadRepository(
                initialRecords =
                    listOf(
                        ThreadSmsRecord(
                            providerId = 11L,
                            threadId = 101L,
                            address = "+1-555-888-0101",
                            body = "Hello from active chat",
                            timestampEpochMs = 1_764_920_040_000L,
                            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                            subId = 1,
                            isRead = true,
                        ),
                    ),
                resolvedThreadId = 101L,
            )
        val recordingSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = onRefreshInbox()
            }
        return LiveConversationViewModel(
            scopedInboxRepository = scopedRepo,
            telephonyThreadRepository = telephonyRepo,
            outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
            backgroundInboxSorter = recordingSorter,
            threadTriageStateDao = db.threadTriageStateDao(),
            ioDispatcher = dispatcher,
            draftSaveDebounceMs = 0L,
        )
    }

    @Test
    fun ui_optionsSheet_showsArchiveForActiveThread_andInvokesExitCallback() {
        var flushedDelayedSend = false
        var archivedCallback: ToggleThreadArchiveResult.Archived? = null
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+15551234567"),
                messages = listOf(samplePersonalMessage()),
                selectedMessageId = null,
                isChatArchived = false,
                isVaultOwnedThread = false,
                actionBridge =
                    testActionBridge(
                        onFlushDelayedSendOnExit = { flushedDelayedSend = true },
                        onToggleThreadArchive = {
                            ToggleThreadArchiveResult.Archived(threadId = 55L, senderAddress = "+15551234567")
                        },
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onThreadArchived = { archivedCallback = it },
                )
            }
        }

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule
            .onNodeWithTag("conversation_menu_archive")
            .assertIsDisplayed()
            .assertTextEquals("Archive")
            .performClick()

        composeRule.waitForIdle()
        assertTrue(flushedDelayedSend)
        assertEquals(
            ToggleThreadArchiveResult.Archived(threadId = 55L, senderAddress = "+15551234567"),
            archivedCallback,
        )
    }

    @Test
    fun ui_optionsSheet_showsUnarchiveForArchivedThread_andHidesForVaultThread() {
        var unarchiveInvoked = false
        var archivedExitTriggered = false
        val archivedState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+15551234567"),
                messages = listOf(samplePersonalMessage()),
                selectedMessageId = null,
                isChatArchived = true,
                isVaultOwnedThread = false,
                actionBridge =
                    testActionBridge(
                        onToggleThreadArchive = {
                            unarchiveInvoked = true
                            ToggleThreadArchiveResult.Unarchived(threadId = 55L, senderAddress = "+15551234567")
                        },
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = archivedState,
                    onThreadArchived = { archivedExitTriggered = true },
                )
            }
        }

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule
            .onNodeWithTag("conversation_menu_archive")
            .assertIsDisplayed()
            .assertTextEquals("Unarchive")
            .performClick()

        composeRule.waitForIdle()
        assertTrue(unarchiveInvoked)
        assertFalse(archivedExitTriggered)
    }

    @Test
    fun ui_optionsSheet_hidesArchiveRowForVaultOwnedThread() {
        val vaultState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+15551234567"),
                messages = listOf(samplePersonalMessage()),
                selectedMessageId = null,
                isChatArchived = false,
                isVaultOwnedThread = true,
                actionBridge =
                    testActionBridge(
                        onToggleThreadArchive = {
                            ToggleThreadArchiveResult.Archived(threadId = 55L, senderAddress = "+15551234567")
                        },
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = vaultState)
            }
        }

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onAllNodesWithTag("conversation_menu_archive").assertCountEquals(0)
    }

    private fun testActionBridge(
        onFlushDelayedSendOnExit: (() -> Unit)? = null,
        onToggleThreadArchive: (suspend () -> ToggleThreadArchiveResult)? = null,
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
            onFlushDelayedSendOnExit = onFlushDelayedSendOnExit,
            onToggleThreadArchive = onToggleThreadArchive,
        )

    private fun samplePersonalMessage(): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse("+15551234567")
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = "sms:1",
                    sender = "+15551234567",
                    body = "See you at 6pm",
                    timestampEpochMs = 1_766_000_000_000L,
                    formattedTime = "10:00 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = "sms:1",
                    category = SmsCategory.PERSONAL,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 0.95,
                    traiHeader = header,
                    normalizedTemplateHash = "hash-1",
                    winningRuleId = "rule-personal",
                    rulePackVersion = "1.0.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Personal sender",
                            traiPriorWeight = 0.0,
                            winningRuleId = "rule-personal",
                            winningSignalSummary = "Personal message",
                            compactCardSummary = "Personal",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )
    }
}
