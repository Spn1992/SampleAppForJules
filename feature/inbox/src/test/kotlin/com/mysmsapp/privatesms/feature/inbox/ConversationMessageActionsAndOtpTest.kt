package com.mysmsapp.privatesms.feature.inbox

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ConversationMessageActionsAndOtpTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: ScopedInboxRepository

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
    @Suppress("ktlint:standard:max-line-length")
    fun `renders per-day separators, sensitive OTP copy chip, long-press 5-action bar, starred state, Draft saved indicator, and captures screenshot`() {
        var selectedActionsMessageId: String? = null
        val initialState = buildSampleActionBarState()
        val stateHolder = ActionBarTestHarness(initialState)
        mountActionBarScreen(stateHolder, onSelectMessage = { selectedActionsMessageId = it })

        assertSeparatorsAndDraftSaved()
        assertSingleTapTogglesInlineMetadataWithoutModalSheet { selectedActionsMessageId }
        assertOtpCopySetsSensitiveClipboard()
        assertIncomingLongPressActionBarAndScreenshot()
        assertActionBarCallbacks(stateHolder)
    }

    private fun buildSampleActionBarState(): ConversationMoveUiState {
        val nowMs = System.currentTimeMillis()
        val yesterdayMs = nowMs - 24L * 60L * 60L * 1000L
        val threadItems =
            listOf(
                IncomingSms(
                    messageId = "msg-otp-yesterday",
                    sender = "AX-HDFCBK-S",
                    body = "482916 is your OTP for HDFC NetBanking login. Valid for 10 mins. Do not share.",
                    timestampEpochMs = yesterdayMs,
                    formattedTime = "6:45 PM",
                ),
                IncomingSms(
                    messageId = "msg-debit-today",
                    sender = "AX-HDFCBK-S",
                    body = "HDFC Bank Credit Card XX4821 used for INR 18,450.00 at AMAZON. Avl Lmt: INR 1,42,000.",
                    timestampEpochMs = nowMs - 120_000L,
                    formattedTime = "10:14 AM",
                ),
                IncomingSms(
                    messageId = "msg-outbound-today",
                    sender = "AX-HDFCBK-S",
                    body = "Received, thanks!",
                    timestampEpochMs = nowMs - 60_000L,
                    formattedTime = "10:15 AM",
                ),
            )
        val evaluated = runBlocking { repository.evaluateAndPersistBatch(threadItems) }
        val sims =
            listOf(
                ActiveSimSlot(
                    subscriptionId = 1,
                    simSlotIndex = 0,
                    carrierName = "Airtel",
                    displayName = "Airtel",
                    isDefaultSms = true,
                ),
            )
        return ConversationMoveUiState(
            threadHeader = TraiHeaderParser.parse("AX-HDFCBK-S"),
            dateLabel = "Today",
            messages = evaluated,
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            starredMessageIds = setOf("msg-debit-today"),
            outboundMetaByMessageId =
                mapOf(
                    "msg-outbound-today" to
                        OutboundMessageMeta(
                            providerUri = "content://sms/303",
                            status = OutboundMessageStatus.SENT,
                            simLabel = "SIM 1",
                            subscriptionId = 1,
                        ),
                ),
            replyDraft = "Thanks, please check my statement",
            isDraftSaved = true,
            availableSims = sims,
            selectedSubscriptionId = 1,
            hasReadPhoneStatePermission = true,
            isSmsRoleHeld = true,
        )
    }

    private fun mountActionBarScreen(
        harness: ActionBarTestHarness,
        onSelectMessage: (String) -> Unit = {},
    ) {
        composeRule.setContent {
            MySmsTheme {
                Box(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(844.dp),
                ) {
                    ConversationMoveRuleScreen(
                        state = harness.screenState,
                        onSelectMessage = onSelectMessage,
                        onLongPressMessage = harness::onLongPress,
                        onCopyMessage = { harness.onCopy() },
                        onForwardMessage = harness::onForward,
                        onToggleStarMessage = harness::onToggleStar,
                        onDeleteMessage = harness::onDelete,
                        onMoveSelectedMessage = harness::onMoveSelected,
                        onDismissSheet = harness::onDismiss,
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertSeparatorsAndDraftSaved() {
        composeRule.onNodeWithText("Yesterday").assertIsDisplayed()
        composeRule.onNodeWithText("Today").assertIsDisplayed()
        val expectedDraftStatus =
            "Draft saved · " +
                SmsSegmentCounter
                    .calculate("Thanks, please check my statement")
                    .formatUserSummary(includeRemaining = true)
        composeRule.onNodeWithText(expectedDraftStatus).assertIsDisplayed()
    }

    private fun assertSingleTapTogglesInlineMetadataWithoutModalSheet(selectedActionsId: () -> String?) {
        composeRule.onNodeWithTag("outbound_sms_bubble_msg-outbound-today").performClick()
        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bubble_inline_metadata_msg-outbound-today").assertIsDisplayed()
        composeRule.onNodeWithTag("bubble_metadata_more_msg-outbound-today").assertIsDisplayed()
        assertEquals(null, selectedActionsId())

        // Collapse again before taking the golden action-bar screenshot
        composeRule.onNodeWithTag("outbound_sms_bubble_msg-outbound-today").performClick()
        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bubble_inline_metadata_msg-outbound-today").assertDoesNotExist()
    }

    private fun assertOtpCopySetsSensitiveClipboard() {
        composeRule
            .onNodeWithTag("copy_otp_chip_msg-otp-yesterday")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        composeRule.onNodeWithText("Copy 482916").performClick()
        composeRule.waitForIdle()

        val clipboard =
            ApplicationProvider
                .getApplicationContext<Context>()
                .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val otpClip = clipboard.primaryClip
        assertEquals("482916", otpClip?.getItemAt(0)?.text?.toString())
        assertTrue(
            "OTP clipboard copy must set EXTRA_IS_SENSITIVE on API 33+",
            otpClip?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true,
        )
    }

    private fun assertIncomingLongPressActionBarAndScreenshot() {
        composeRule.onNodeWithTag("sms_bubble_msg-debit-today").performTouchInput { longClick() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("message_action_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("message_action_close").assertIsDisplayed()
        composeRule.onNodeWithTag("message_action_reply").assertIsDisplayed()
        composeRule.onNodeWithTag("message_action_copy").assertIsDisplayed()
        composeRule.onNodeWithTag("message_action_forward").assertIsDisplayed()
        composeRule.onNodeWithTag("message_action_delete").assertIsDisplayed()
        composeRule.onNodeWithTag("message_action_overflow").assertIsDisplayed()

        val actionBarPng = File("src/test/screenshots/conversation_message_actions_and_otp.png")
        saveRootScreenshot(actionBarPng)
    }

    private fun assertActionBarCallbacks(harness: ActionBarTestHarness) {
        composeRule.onNodeWithTag("message_action_overflow").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("message_action_star").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue("msg-debit-today" !in harness.screenState.starredMessageIds)

        composeRule.onNodeWithTag("message_action_forward").performClick()
        composeRule.waitForIdle()
        assertEquals(1, harness.forwardedBodies.size)
        assertTrue(harness.forwardedBodies.single().contains("18,450.00"))

        composeRule.onNodeWithTag("outbound_sms_bubble_msg-outbound-today").performTouchInput { longClick() }
        composeRule.waitForIdle()
        assertTrue(harness.longPressedOutbound)
        composeRule.onNodeWithTag("message_action_delete").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("delete_message_confirmation_dialog").assertIsDisplayed()
        assertTrue("Delete must not trigger before confirmation", harness.deletedIds.isEmpty())
        composeRule.onNodeWithTag("delete_message_cancel_button").performClick()
        composeRule.waitForIdle()
        assertTrue("Cancelling confirmation must not delete message", harness.deletedIds.isEmpty())

        composeRule.onNodeWithTag("message_action_delete").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("delete_message_confirm_button")
            .assertContentDescriptionEquals("Delete: Delete message?")
            .performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("msg-outbound-today"), harness.deletedIds)

        composeRule.onNodeWithTag("sms_bubble_msg-debit-today").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("message_action_overflow").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("message_action_move_to").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(harness.moveTriggered)
    }

    private fun saveRootScreenshot(file: File) {
        composeRule
            .onNode(
                androidx.compose.ui.test
                    .isRoot(),
            ).captureRoboImage(file = file)
    }

    private class ActionBarTestHarness(
        initialState: ConversationMoveUiState,
    ) {
        var screenState by mutableStateOf(initialState)
        val forwardedBodies = mutableListOf<String>()
        val deletedIds = mutableListOf<String>()
        var moveTriggered = false
        var longPressedOutbound = false

        fun onLongPress(id: String) {
            if (id == "msg-outbound-today") longPressedOutbound = true
            screenState =
                screenState.copy(
                    selectedMessageId = id,
                    activeSheetMode = ActiveSheetMode.MESSAGE_ACTION_BAR,
                )
        }

        fun onCopy() {
            screenState = screenState.copy(activeSheetMode = ActiveSheetMode.NONE)
        }

        fun onForward(message: com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage) {
            forwardedBodies += message.sms.body
            screenState = screenState.copy(activeSheetMode = ActiveSheetMode.NONE)
        }

        fun onToggleStar(id: String) {
            val next =
                if (id in screenState.starredMessageIds) {
                    screenState.starredMessageIds - id
                } else {
                    screenState.starredMessageIds + id
                }
            screenState = screenState.copy(starredMessageIds = next)
        }

        fun onDelete(message: com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage) {
            deletedIds += message.sms.messageId
            screenState = screenState.copy(activeSheetMode = ActiveSheetMode.NONE)
        }

        fun onMoveSelected() {
            moveTriggered = true
            screenState = screenState.copy(activeSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE)
        }

        fun onDismiss() {
            screenState = screenState.copy(activeSheetMode = ActiveSheetMode.NONE)
        }
    }
}
