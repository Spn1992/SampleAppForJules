package com.mysmsapp.privatesms.feature.inbox

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.QuickReplyDefaults
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.common.VoiceTypingSupport
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveT2InboxReplyExtrasTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun replyBar_showsSignaturePreviewAndCountsSignatureTowardLiveSegments() {
        val globalSig = "-- Sent from PrivateSMS"
        val body150 = "A".repeat(150)

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+919876543210"),
                            contactDisplayName = "Aditi",
                            messages = emptyList(),
                            selectedMessageId = null,
                            activeSheetMode = ActiveSheetMode.NONE,
                            replyDraft = body150,
                            isSignatureEnabled = true,
                            globalSignature = globalSig,
                            selectedSubscriptionId = 1,
                        ),
                )
            }
        }

        composeRule.onNodeWithTag("conversation_signature_preview").assertIsDisplayed()
        composeRule.onNodeWithText(globalSig, substring = true).assertIsDisplayed()
        composeRule
            .onNodeWithTag("conversation_segment_counter")
            .assertIsDisplayed()
            .assertTextContains("2 SMS", substring = true)
    }

    @Test
    fun inboxSignatureResolver_prefersPerSimSignatureOverGlobal() {
        val resolvedSim2 =
            SmsSignatureResolver.resolveActiveSignature(
                isSignatureEnabled = true,
                globalSignature = "-- Global",
                perSimSignatures = mapOf(2 to "-- Work SIM"),
                selectedSubscriptionId = 2,
            )
        val resolvedSim1 =
            SmsSignatureResolver.resolveActiveSignature(
                isSignatureEnabled = true,
                globalSignature = "-- Global",
                perSimSignatures = mapOf(2 to "-- Work SIM"),
                selectedSubscriptionId = 1,
            )
        assertEquals("-- Work SIM", resolvedSim2)
        assertEquals("-- Global", resolvedSim1)
        assertEquals("Hello\n-- Work SIM", SmsSignatureResolver.applySignatureToBody("Hello", resolvedSim2))
    }

    @Test
    fun replyBar_expandsQuickReplyTemplatesAndInsertsSelectedTemplate() {
        var draft by mutableStateOf("")

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+919876543210"),
                            contactDisplayName = "Aditi",
                            messages = emptyList(),
                            selectedMessageId = null,
                            activeSheetMode = ActiveSheetMode.NONE,
                            replyDraft = draft,
                        ),
                    onReplyDraftChanged = { draft = it },
                    onInsertQuickReplyTemplate = { template ->
                        draft = QuickReplyDefaults.insertTemplate(draft, template)
                    },
                )
            }
        }

        composeRule.onNodeWithTag("conversation_quick_reply_toggle_button").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("conversation_quick_reply_strip").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_quick_reply_chip_0").assertIsDisplayed().performClick()

        assertEquals(QuickReplyDefaults.DEFAULT_TEMPLATES.first(), draft)
    }

    @Test
    fun replyBar_voiceTypingShowsGracefulFallbackWhenNoRecognizerInstalled() {
        val intent = VoiceTypingSupport.buildRecognizeSpeechIntent("Speak your reply")
        assertEquals(RecognizerIntent.ACTION_RECOGNIZE_SPEECH, intent.action)
        assertEquals(
            RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL),
        )
        val okData =
            Intent().apply {
                putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf("On my way home"))
            }
        assertEquals("On my way home", VoiceTypingSupport.extractSpokenText(Activity.RESULT_OK, okData))
        assertNull(VoiceTypingSupport.extractSpokenText(Activity.RESULT_CANCELED, okData))

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+919876543210"),
                            contactDisplayName = "Aditi",
                            messages = emptyList(),
                            selectedMessageId = null,
                            activeSheetMode = ActiveSheetMode.NONE,
                        ),
                )
            }
        }

        // Robolectric has no system speech recognizer registered -> graceful inline hint banner
        composeRule.onNodeWithTag("conversation_voice_typing_button").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("conversation_action_feedback_banner").assertIsDisplayed()
        composeRule.onNodeWithText("No system voice typing service", substring = true).assertIsDisplayed()
    }
}
