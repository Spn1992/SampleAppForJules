package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
}
