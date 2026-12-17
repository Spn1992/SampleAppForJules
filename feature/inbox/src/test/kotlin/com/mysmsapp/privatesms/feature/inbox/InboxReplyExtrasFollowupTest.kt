package com.mysmsapp.privatesms.feature.inbox

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.common.VoiceTypingSupport
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
class InboxReplyExtrasFollowupTest {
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
    fun signaturePreview_hidesDisableButtonWhenNoToggleCallbackProvided() {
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
                            isSignatureEnabled = true,
                            globalSignature = "-- Sent from PrivateSMS",
                        ),
                )
            }
        }

        composeRule.onNodeWithTag("conversation_signature_preview").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_signature_hide_button").assertDoesNotExist()
    }

    @Test
    fun signaturePreview_invokesToggleCallbackWhenProvided() {
        var toggledValue: Boolean? = null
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
                            isSignatureEnabled = true,
                            globalSignature = "-- Sent from PrivateSMS",
                        ),
                    onToggleSignatureEnabled = { toggledValue = it },
                )
            }
        }

        composeRule.onNodeWithTag("conversation_signature_hide_button").assertIsDisplayed().performClick()
        assertEquals(false, toggledValue)
    }

    @Test
    fun voiceTyping_insideReplyBarAppendsToLocalDraftWhenReplyDraftStateFlowIsNull() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        registerDummySpeechRecognizer(context)

        val spokenIntent =
            Intent().apply {
                putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf("see you soon"))
            }
        val fakeRegistryOwner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry =
                    object : ActivityResultRegistry() {
                        override fun <I, O> onLaunch(
                            requestCode: Int,
                            contract: ActivityResultContract<I, O>,
                            input: I,
                            options: ActivityOptionsCompat?,
                        ) {
                            dispatchResult(requestCode, ActivityResult(Activity.RESULT_OK, spokenIntent))
                        }
                    }
            }
        val reportedDrafts = mutableListOf<String>()

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides fakeRegistryOwner) {
                MySmsTheme {
                    ConversationMoveRuleScreen(
                        state =
                            ConversationMoveUiState(
                                threadHeader = TraiHeaderParser.parse("+919876543210"),
                                contactDisplayName = "Aditi",
                                messages = emptyList(),
                                selectedMessageId = null,
                                activeSheetMode = ActiveSheetMode.NONE,
                                replyDraft = "",
                            ),
                        replyDraftStateFlow = null,
                        onReplyDraftChanged = { reportedDrafts += it },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("conversation_reply_input").performTextInput("Hello")
        composeRule.onNodeWithTag("conversation_voice_typing_button").performClick()

        composeRule
            .onNodeWithTag("conversation_reply_input")
            .assertTextContains("Hello see you soon", substring = true)
        assertEquals("Hello see you soon", reportedDrafts.last())
    }

    @Test
    fun liveConversationViewModel_reloadsPerSimSignaturesOnRefreshWithoutClobberingOverrides() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                db.appMetadataDao().upsert(AppMetadataEntity(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L, 1_000L))
                db.appMetadataDao().upsert(AppMetadataEntity(SmsSignatureResolver.simSignatureKey(1), "-- SIM 1", 1_000L, 1_000L))
                db.appMetadataDao().upsert(AppMetadataEntity(SmsSignatureResolver.simSignatureKey(2), "-- SIM 2", 1_000L, 1_000L))

                var sims = emptyList<ActiveSimSlot>()
                val simProvider =
                    object : ActiveSimProvider {
                        override fun hasReadPhoneStatePermission(): Boolean = sims.isNotEmpty()

                        override fun getActiveSims(): List<ActiveSimSlot> = sims

                        override fun getDefaultSmsSubscriptionId(): Int = sims.firstOrNull()?.subscriptionId ?: -1
                    }
                val viewModel =
                    LiveConversationViewModel(
                        scopedInboxRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined),
                        telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(emptyList()),
                        outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                        activeSimProvider = simProvider,
                        appMetadataDao = db.appMetadataDao(),
                        ioDispatcher = Dispatchers.Unconfined,
                    )

                viewModel.setPerSimSignature(1, "-- In-session override")
                sims =
                    listOf(
                        ActiveSimSlot(1, 0, "Airtel", "Personal", isDefaultSms = true),
                        ActiveSimSlot(2, 1, "Jio", "Work", isDefaultSms = false),
                    )
                viewModel.refreshSimAndRoleState()

                assertEquals("-- In-session override", viewModel.uiState.value.perSimSignatures[1])
                assertEquals("-- SIM 2", viewModel.uiState.value.perSimSignatures[2])

                viewModel.setPerSimSignature(2, "")
                viewModel.refreshSimAndRoleState()
                assertFalse(2 in viewModel.uiState.value.perSimSignatures)
            } finally {
                db.close()
            }
        }

    @Test
    fun launchVoiceTyping_catchesActivityNotFoundExceptionCleanly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        registerDummySpeechRecognizer(context)

        var launchAttempted = false
        var unavailableCount = 0
        VoiceTypingSupport.launchVoiceTyping(
            context = context,
            prompt = "Speak your reply",
            launchIntent = {
                launchAttempted = true
                throw ActivityNotFoundException("No recognizer")
            },
            onUnavailable = { unavailableCount += 1 },
        )
        assertTrue(launchAttempted)
        assertEquals(1, unavailableCount)
    }

    private fun registerDummySpeechRecognizer(context: Context) {
        val component = ComponentName("com.example.speech", "com.example.speech.RecognizerActivity")
        val shadowPm = Shadows.shadowOf(context.packageManager)
        shadowPm.addActivityIfNotPresent(component)
        val filter =
            IntentFilter(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
            }
        shadowPm.addIntentFilterForActivity(component, filter)
    }
}
