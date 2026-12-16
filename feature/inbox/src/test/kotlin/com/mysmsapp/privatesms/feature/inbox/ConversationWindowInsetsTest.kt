package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ConversationWindowInsetsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: ScopedInboxRepository

    private val sampleMessages =
        listOf(
            IncomingSms(
                messageId = "msg-1",
                sender = "AX-HDFCBK-S",
                body = "Your account XX1234 was debited by INR 500.00.",
                timestampEpochMs = 1_764_920_040_000L,
                formattedTime = "10:14 AM",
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
    fun `reply bar clears 3-button nav bar and IME without double-applying bottom padding`() {
        val evaluated = runBlocking { repository.evaluateAndPersistBatch(sampleMessages) }
        val uiState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("AX-HDFCBK-S"),
                messages = evaluated,
                selectedMessageId = "msg-1",
                activeSheetMode = ActiveSheetMode.NONE,
                replyDraft = "Thanks",
            )

        var hostView: View? = null
        var density: Density? = null

        composeRule.setContent {
            hostView = LocalView.current
            density = LocalDensity.current
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    ConversationMoveRuleScreen(
                        state = uiState,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val view = requireNotNull(hostView)
        val dens = requireNotNull(density)
        val rootHeightDp = with(dens) { view.height.toDp() }
        val statusBarPx = with(dens) { 24.dp.toPx().roundToInt() }
        val navBarPx = with(dens) { 48.dp.toPx().roundToInt() }
        val imePx = with(dens) { 280.dp.toPx().roundToInt() }

        // 1. Baseline (0 insets)
        val baselineSendBottom =
            composeRule
                .onNodeWithTag("conversation_send_button")
                .getUnclippedBoundsInRoot()
                .bottom

        // 2. Dispatch 3-button navigation bar (48dp) + status bar (24dp), IME closed
        composeRule.runOnIdle {
            val navOnlyInsets =
                WindowInsetsCompat
                    .Builder()
                    .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, statusBarPx, 0, 0))
                    .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, navBarPx))
                    .setInsets(WindowInsetsCompat.Type.ime(), Insets.NONE)
                    .build()
            ViewCompat.dispatchApplyWindowInsets(view, navOnlyInsets)
        }
        composeRule.waitForIdle()

        val navReplyInputBounds =
            composeRule
                .onNodeWithTag("conversation_reply_input")
                .getUnclippedBoundsInRoot()
        val navSendBounds =
            composeRule
                .onNodeWithTag("conversation_send_button")
                .getUnclippedBoundsInRoot()

        assertTrue(
            "Reply input bottom (${navReplyInputBounds.bottom}) must sit above 48dp 3-button nav bar (max ${rootHeightDp - 48.dp})",
            navReplyInputBounds.bottom <= rootHeightDp - 48.dp + 1.dp,
        )
        assertTrue(
            "Send button bottom (${navSendBounds.bottom}) must sit above 48dp 3-button nav bar (max ${rootHeightDp - 48.dp})",
            navSendBounds.bottom <= rootHeightDp - 48.dp + 1.dp,
        )
        val navShiftDp = (baselineSendBottom - navSendBounds.bottom).value
        assertTrue(
            "Expected send button to shift up by ~48dp for 3-button nav bar, actual=${navShiftDp}dp",
            abs(navShiftDp - 48f) <= 2f,
        )

        // 3. Dispatch 3-button nav bar (48dp) + IME (280dp) simultaneously
        composeRule.runOnIdle {
            val navAndImeInsets =
                WindowInsetsCompat
                    .Builder()
                    .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, statusBarPx, 0, 0))
                    .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, navBarPx))
                    .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, imePx))
                    .build()
            ViewCompat.dispatchApplyWindowInsets(view, navAndImeInsets)
        }
        composeRule.waitForIdle()

        val imeSendBounds =
            composeRule
                .onNodeWithTag("conversation_send_button")
                .getUnclippedBoundsInRoot()
        assertTrue(
            "Send button bottom (${imeSendBounds.bottom}) must sit above 280dp IME (max ${rootHeightDp - 280.dp})",
            imeSendBounds.bottom <= rootHeightDp - 280.dp + 1.dp,
        )
        val imeShiftDp = (baselineSendBottom - imeSendBounds.bottom).value
        assertTrue(
            "Expected send button to shift up by ~280dp (NOT 328dp double-padded), actual=${imeShiftDp}dp",
            abs(imeShiftDp - 280f) <= 2f,
        )
    }

    @Test
    fun `move message bottom sheet actions clear 3-button navigation bar`() {
        val evaluated = runBlocking { repository.evaluateAndPersistBatch(sampleMessages) }
        val uiState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("AX-HDFCBK-S"),
                messages = evaluated,
                selectedMessageId = "msg-1",
                activeSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE,
                selectedDestination = evaluated.first().decision.category,
                selectedScope = RuleScope.SIMILAR_MESSAGES,
            )

        var hostView: View? = null
        var density: Density? = null

        composeRule.setContent {
            hostView = LocalView.current
            density = LocalDensity.current
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    ConversationMoveRuleScreen(state = uiState)
                }
            }
        }
        composeRule.waitForIdle()

        val view = requireNotNull(hostView)
        val dens = requireNotNull(density)
        val rootHeightDp = with(dens) { view.height.toDp() }
        val navBarPx = with(dens) { 48.dp.toPx().roundToInt() }

        composeRule.runOnIdle {
            val navOnlyInsets =
                WindowInsetsCompat
                    .Builder()
                    .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, navBarPx))
                    .build()
            ViewCompat.dispatchApplyWindowInsets(view, navOnlyInsets)
        }
        composeRule.waitForIdle()

        val ctaBounds =
            composeRule
                .onNodeWithTag("just_this_message_cta")
                .getUnclippedBoundsInRoot()
        assertTrue(
            "Bottom sheet CTA bottom (${ctaBounds.bottom}) must sit above 48dp 3-button nav bar (max ${rootHeightDp - 48.dp})",
            ctaBounds.bottom <= rootHeightDp - 48.dp + 1.dp,
        )
    }
}
