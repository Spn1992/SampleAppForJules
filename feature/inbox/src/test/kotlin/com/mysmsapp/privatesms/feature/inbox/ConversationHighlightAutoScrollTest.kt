package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConversationHighlightAutoScrollTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: ScopedInboxRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = ScopedInboxRepository(database)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun conversationMoveRuleScreen_autoScrollsToHighlightedMessageInLongThread() {
        val threadItems =
            (1..30).map { index ->
                val body =
                    if (index == 28) {
                        "Matched bank reference UPI Ref 634910284112 debited Rs. 2,450"
                    } else {
                        "Routine alert #$index for account XX4821"
                    }
                IncomingSms(
                    messageId = "sms:$index",
                    sender = "AX-HDFCBK-T",
                    body = body,
                    timestampEpochMs = 1_765_000_000_000L + index * 60_000L,
                    formattedTime = "10:${index.toString().padStart(2, '0')} AM",
                )
            }
        val evaluated = runBlocking { repository.evaluateAndPersistBatch(threadItems) }

        val uiState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("AX-HDFCBK-T"),
                dateLabel = "Today",
                messages = evaluated,
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                highlightedMessageId = "sms:28",
            )

        composeRule.setContent {
            MySmsTheme {
                Box(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(640.dp),
                ) {
                    ConversationMoveRuleScreen(state = uiState)
                }
            }
        }

        composeRule.waitForIdle()
        composeRule
            .onNodeWithText("Matched bank reference UPI Ref 634910284112 debited Rs. 2,450", substring = true)
            .assertIsDisplayed()
    }

    @Test
    fun conversationMoveRuleScreen_pinActionShowsStickyBannerJumpsToOldMessageAndUnpins() {
        val threadItems =
            (1..30).map { index ->
                val body =
                    if (index == 2) {
                        "Gate code is 7742 and flat number 14B"
                    } else {
                        "Routine update #$index in long thread"
                    }
                IncomingSms(
                    messageId = "sms:$index",
                    sender = "+919820144120",
                    body = body,
                    timestampEpochMs = 1_765_000_000_000L + index * 60_000L,
                    formattedTime = "10:${index.toString().padStart(2, '0')} AM",
                )
            }
        val evaluated = runBlocking { repository.evaluateAndPersistBatch(threadItems) }

        val uiState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                dateLabel = "Today",
                messages = evaluated,
                selectedMessageId = "sms:2",
                activeSheetMode = ActiveSheetMode.MESSAGE_ACTION_BAR,
            )

        composeRule.setContent {
            MySmsTheme {
                Box(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(640.dp),
                ) {
                    ConversationMoveRuleScreen(state = uiState)
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("message_action_overflow").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("message_action_pin").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_pinned_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_pinned_banner_jump").performClick()
        composeRule.waitForIdle()

        composeRule
            .onAllNodesWithText("Gate code is 7742 and flat number 14B", substring = true)
            .assertCountEquals(2)

        composeRule.onNodeWithTag("conversation_pinned_banner_unpin").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_pinned_banner").assertDoesNotExist()
    }

    @Test
    fun conversationMoveRuleScreen_dateJumpTriggersFromSearchBarAndOptionsSheet() {
        val zone = ZoneId.systemDefault()
        var jumpedEpochDay: Long? = null
        val uiState = createDateJumpUiState(zone) { day -> jumpedEpochDay = day }

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(640.dp)) {
                    ConversationMoveRuleScreen(state = uiState)
                }
            }
        }

        // Open search bar and trigger calendar date picker modal
        composeRule.onNodeWithTag("conversation_search_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_thread_search_date_jump").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_jump_to_date_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_jump_to_date_confirm").performClick()
        composeRule.waitForIdle()

        assertEquals(LocalDate.now(zone).toEpochDay(), jumpedEpochDay)

        // Close search bar, open overflow -> ConversationOptionsSheet -> Jump to date
        composeRule.onNodeWithTag("conversation_thread_search_close").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_jump_to_date").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_jump_to_date_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_jump_to_date_dismiss").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_jump_to_date_dialog").assertDoesNotExist()
    }

    private fun createDateJumpUiState(
        zone: ZoneId,
        onJumpToDateEpochDay: (Long) -> Unit,
    ): ConversationMoveUiState {
        val todayStart =
            LocalDate
                .now(zone)
                .atStartOfDay(zone)
                .toInstant()
                .toEpochMilli()
        val olderDayStart =
            LocalDate
                .now(zone)
                .minusDays(5)
                .atStartOfDay(zone)
                .toInstant()
                .toEpochMilli()
        val evaluated =
            runBlocking {
                repository.evaluateAndPersistBatch(
                    listOf(
                        IncomingSms(
                            messageId = "sms:1",
                            sender = "+919820144120",
                            body = "Payment receipt from five days ago",
                            timestampEpochMs = olderDayStart + 3_600_000L,
                            formattedTime = "10:00 AM",
                        ),
                        IncomingSms(
                            messageId = "sms:2",
                            sender = "+919820144120",
                            body = "Today's confirmation message",
                            timestampEpochMs = todayStart + 3_600_000L,
                            formattedTime = "10:00 AM",
                        ),
                    ),
                )
            }
        return ConversationMoveUiState(
            threadHeader = TraiHeaderParser.parse("+919820144120"),
            dateLabel = "Today",
            messages = evaluated,
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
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
                    onJumpToDateEpochDay = onJumpToDateEpochDay,
                ),
        )
    }
}
