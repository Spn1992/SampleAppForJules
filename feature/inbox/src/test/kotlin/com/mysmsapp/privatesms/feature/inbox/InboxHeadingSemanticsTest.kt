package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class InboxHeadingSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: ScopedInboxRepository

    private val threadMessages =
        listOf(
            IncomingSms(
                messageId = "msg-debit-1",
                sender = "AX-HDFCBK-S",
                body =
                    "HDFC Bank Credit Card XX4821 used for INR 18,450.00 at AMAZON. " +
                        "To check EMI eligibility log on hdfcbk.io/emi T&C Apply",
                timestampEpochMs = 1_764_920_040_000L,
                formattedTime = "10:14 AM",
            ),
            IncomingSms(
                messageId = "msg-loan-2",
                sender = "AX-HDFCBK-S",
                body = "Dear Customer, Pre-approved Personal Loan of Rs. 5,00,000 on A/c XX1902. Check eligibility: hdfcbk.io/pl",
                timestampEpochMs = 1_764_925_320_000L,
                formattedTime = "11:42 AM",
            ),
        )

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = ScopedInboxRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `conversation top bar and both bottom sheet titles expose Heading semantics`() {
        val evaluated = runBlocking { repository.evaluateAndPersistBatch(threadMessages) }
        var uiState by mutableStateOf(
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("AX-HDFCBK-S"),
                messages = evaluated,
                selectedMessageId = "msg-loan-2",
                activeSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE,
                selectedDestination = SmsCategory.PROMOTIONS,
                selectedScope = RuleScope.SIMILAR_MESSAGES,
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                Box(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(844.dp),
                ) {
                    ConversationMoveRuleScreen(
                        state = uiState,
                        onOpenWhyIsThisHere = {
                            uiState = uiState.copy(activeSheetMode = ActiveSheetMode.WHY_IS_THIS_HERE)
                        },
                        onDismissSheet = {
                            uiState = uiState.copy(activeSheetMode = ActiveSheetMode.NONE)
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("AX-HDFCBK-S")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText("Move message & set rule")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule.onNodeWithTag("why_is_this_here_card").performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Why is this here?")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun `AllMessagesScreen title exposes Heading semantics and subtitle does not`() {
        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = emptyList(),
                    highlightedSmsId = null,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("All Messages (0)")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText("System Telephony source of truth · Every SMS preserved")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
    }
}
