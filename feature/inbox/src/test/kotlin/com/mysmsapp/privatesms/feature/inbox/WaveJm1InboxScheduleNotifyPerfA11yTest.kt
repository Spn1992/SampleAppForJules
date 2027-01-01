package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.os.Build
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.component.DateTimePickerMath
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPreset
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveJm1InboxScheduleNotifyPerfA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `long press on Send button opens schedule sheet and picker math merges UTC date with local time`() {
        var scheduleOpenedCount = 0
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                replyDraft = "Running 10 minutes late",
                isSmsRoleHeld = true,
                showScheduleSheet = false,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onOpenScheduleSheet = { scheduleOpenedCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_send_button").performTouchInput { longClick() }
        composeRule.waitForIdle()
        assertEquals(1, scheduleOpenedCount)

        val zone = ZoneId.of("UTC")
        val utcDateMillis = Instant.parse("2026-12-25T00:00:00Z").toEpochMilli()
        val existingMillis = Instant.parse("2026-12-20T14:30:00Z").toEpochMilli()
        val merged =
            DateTimePickerMath.combinePickedDateUtcMillisWithTime(
                pickedUtcDateMillis = utcDateMillis,
                baseEpochMillis = existingMillis,
                zoneId = zone,
            )
        val mergedLocal = Instant.ofEpochMilli(merged).atZone(zone)
        assertEquals(2026, mergedLocal.year)
        assertEquals(12, mergedLocal.monthValue)
        assertEquals(25, mergedLocal.dayOfMonth)
        assertEquals(14, mergedLocal.hour)
        assertEquals(30, mergedLocal.minute)
    }

    @Test
    fun `inline scheduled message card renders in thread and triggers edit send now and cancel actions`() {
        val scheduledUuid = "sched-inline-1"
        val futureMillis = System.currentTimeMillis() + 7_200_000L
        var sendNowUuid: String? = null
        var cancelUuid: String? = null
        var editedPair: Pair<String, String>? = null

        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                pendingScheduledMessages =
                    listOf(
                        InlineScheduledMessageUiModel(
                            scheduleUuid = scheduledUuid,
                            bodyText = "Happy birthday!",
                            scheduledForEpochMillis = futureMillis,
                            simLabel = "SIM 1",
                        ),
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onEditScheduledMessage = { uuid, body, _ -> editedPair = uuid to body },
                    onSendScheduledMessageNow = { sendNowUuid = it },
                    onCancelScheduledMessage = { cancelUuid = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inline_scheduled_message_$scheduledUuid").assertIsDisplayed()
        composeRule.onNodeWithText("Happy birthday!").assertIsDisplayed()

        composeRule.onNodeWithTag("inline_scheduled_send_now_$scheduledUuid").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InlineScheduledActionConfirmTestTags.SEND_NOW_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(InlineScheduledActionConfirmTestTags.SEND_NOW_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inline_scheduled_cancel_$scheduledUuid").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InlineScheduledActionConfirmTestTags.CANCEL_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(InlineScheduledActionConfirmTestTags.CANCEL_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inline_scheduled_edit_$scheduledUuid").performClick()
        composeRule.waitForIdle()

        assertEquals(scheduledUuid, sendNowUuid)
        assertEquals(scheduledUuid, cancelUuid)
        composeRule.onNodeWithTag("inline_scheduled_edit_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("inline_scheduled_edit_save_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(scheduledUuid to "Happy birthday!", editedPair)
    }

    @Test
    fun `EditScheduledMessageDialog exposes error semantics and inline_scheduled_edit_error on empty body`() {
        val futureMillis = System.currentTimeMillis() + 3_600_000L
        val scheduledUuid = "uuid-inline-edit-error"
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                pendingScheduledMessages =
                    listOf(
                        InlineScheduledMessageUiModel(
                            scheduleUuid = scheduledUuid,
                            bodyText = "Initial body",
                            scheduledForEpochMillis = futureMillis,
                        ),
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inline_scheduled_edit_$scheduledUuid").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inline_scheduled_edit_body_field").performTextClearance()
        composeRule.onNodeWithTag("inline_scheduled_edit_save_btn").performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("inline_scheduled_edit_body_field")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
        composeRule
            .onNodeWithTag("inline_scheduled_edit_error", useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun `schedule sheet with CUSTOM preset exposes Material 3 DatePicker and TimePicker dialogs`() {
        val futureMillis = System.currentTimeMillis() + 3_600_000L
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                replyDraft = "Custom scheduled test",
                showScheduleSheet = true,
                selectedSchedulePreset = ScheduleSendPreset.CUSTOM,
                customScheduledEpochMillis = futureMillis,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inbox_schedule_pick_date_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("inbox_schedule_pick_time_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("inbox_schedule_pick_time_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inbox_schedule_time_picker_dialog").assertIsDisplayed()
    }

    @Test
    fun `per-chat notification settings sheet opens from overflow menu and updates mute and alert style`() {
        var mutedSelection: Boolean? = null
        var modeSelection: ChatNotificationMode? = null
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onToggleMuteChat = { mutedSelection = it },
                    onSelectNotificationMode = { modeSelection = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_notification_settings").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("chat_notif_mute_row").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("chat_notif_mode_PRIORITY").performClick()
        composeRule.waitForIdle()

        assertEquals(true, mutedSelection)
        assertEquals(ChatNotificationMode.PRIORITY, modeSelection)
    }

    @Test
    fun `LiveConversationViewModel persists mute under canonical thread key and observes inline scheduled ledger`() =
        runBlocking {
            val threadId = 42L
            val recipient = "+919820144120"
            val ledgerDao = db.scheduledMessageLedgerDao()
            val triageDao = db.threadTriageStateDao()
            val metadataDao = db.appMetadataDao()
            val nowMillis = System.currentTimeMillis()
            val futureMillis = nowMillis + 7_200_000L

            ledgerDao.upsertMessage(
                ScheduledMessageEntity(
                    scheduleUuid = "sched-vm-1",
                    conversationId = threadId,
                    recipientAddress = recipient,
                    recipientDisplayName = "Rohan",
                    bodyText = "Initial scheduled text",
                    subId = 1,
                    simLabel = "SIM 1",
                    scheduledForEpochMillis = futureMillis,
                    exactAlarmGranted = true,
                    state = ScheduledMessageState.SCHEDULED.name,
                    attemptCount = 0,
                    createdAtEpochMillis = nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
            )

            val viewModel =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(sampleMoveRuleThreadRecords(threadId), threadId),
                    outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                    threadTriageStateDao = triageDao,
                    appMetadataDao = metadataDao,
                    scheduledMessageLedgerDao = ledgerDao,
                    appContext = context,
                )

            viewModel.bindConversation(senderAddress = recipient, threadId = threadId)

            assertEquals(1, viewModel.uiState.value.pendingScheduledMessages.size)
            assertEquals(
                "Initial scheduled text",
                viewModel.uiState.value.pendingScheduledMessages
                    .first()
                    .bodyText,
            )

            viewModel.setChatMuted(true)
            viewModel.setChatNotificationMode(ChatNotificationMode.SILENT)

            assertTrue(viewModel.uiState.value.isChatMuted)
            assertEquals(ChatNotificationMode.SILENT, viewModel.uiState.value.chatNotificationMode)
            val persistedTriage = triageDao.getByThreadKey("thread:$threadId")
            assertNotNull(persistedTriage)
            assertTrue(persistedTriage?.isMuted == true)

            viewModel.setChatMuted(false)
            assertFalse(viewModel.uiState.value.isChatMuted)
            assertFalse(triageDao.getByThreadKey("thread:$threadId")?.isMuted == true)
        }

    @Test
    fun `openThreadGallery uses loaded records without triggering an unbounded full thread scan`() =
        runBlocking {
            var fullScanCalls = 0
            val initialRecords = sampleMoveRuleThreadRecords(7L)
            val repo =
                object : TelephonyThreadRepository {
                    override suspend fun loadMessagesForThread(
                        threadId: Long,
                        fallbackAddress: String?,
                    ): List<ThreadSmsRecord> {
                        fullScanCalls++
                        return initialRecords
                    }

                    override suspend fun resolveThreadId(address: String): Long = 7L

                    override suspend fun markThreadAsRead(
                        threadId: Long,
                        fallbackAddress: String?,
                    ): Int = 0

                    override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
                }
            val viewModel =
                createTestLiveConversationViewModel(
                    context = context,
                    repository = scopedRepository,
                    telephonyThreadRepository = repo,
                )

            viewModel.bindConversation(senderAddress = "AX-HDFCBK-S", threadId = 7L)
            val scansAfterBind = fullScanCalls
            viewModel.openThreadGallery()
            assertEquals(scansAfterBind, fullScanCalls)
        }

    @Test
    fun `InboxFormattingCache reuses DateTimeFormatter instances and hoists whitespace regex`() {
        val first = InboxFormattingCache.dateTimeFormatter("d MMM yyyy", Locale.US)
        val second = InboxFormattingCache.dateTimeFormatter("d MMM yyyy", Locale.US)
        assertSame(first, second)
        assertEquals(
            listOf("Hello", "world", "test"),
            "Hello   world\t\ntest".split(InboxFormattingCache.WHITESPACE_REGEX),
        )
    }

    @Test
    fun `ConversationMoveRuleScreen renders cleanly at 200 percent font scale`() {
        val futureMillis = System.currentTimeMillis() + 3_600_000L
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("Rohan Sharma"),
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                dateLabel = "Today",
                replyDraft = "See you soon",
                pendingScheduledMessages =
                    listOf(
                        InlineScheduledMessageUiModel(
                            scheduleUuid = "sched-scale-1",
                            bodyText = "Scaled scheduled message",
                            scheduledForEpochMillis = futureMillis,
                        ),
                    ),
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    ConversationMoveRuleScreen(state = state)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_date_separator").assertDoesNotExist()
        composeRule.onNodeWithTag("inline_scheduled_message_sched-scale-1").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_send_button").assertIsDisplayed()
    }
}
