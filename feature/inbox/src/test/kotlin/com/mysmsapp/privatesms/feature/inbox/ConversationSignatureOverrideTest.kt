package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ConversationSignatureOverride
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ConversationSignatureOverrideTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun liveConversationViewModel_loadsPersistsShortCodeSuppressionAndDeletesKeyOnInherit() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val threadId = 567L
                val shortCode = "56767"
                val canonicalKey = PerThreadNotificationChannelManager.canonicalThreadKey(threadId, shortCode)!!
                val threadMetaKey = SmsSignatureResolver.threadSignatureKey(canonicalKey)
                seedShortCodeSignatureOverride(db, threadMetaKey)

                val viewModel = buildConversationViewModel(context, db, threadId)
                viewModel.bindConversation(senderAddress = shortCode, threadId = threadId)
                assertEquals(ConversationSignatureOverride.Disabled, viewModel.uiState.value.conversationSignatureOverride)
                assertNull(viewModel.uiState.value.activeSignature)

                // Set custom override -> persists trimmed text and overrides per-SIM & global
                viewModel.setConversationSignatureOverride(ConversationSignatureOverride.Custom("  -- Custom Chat  "))
                assertEquals(
                    ConversationSignatureOverride.Custom("-- Custom Chat"),
                    viewModel.uiState.value.conversationSignatureOverride,
                )
                assertEquals("-- Custom Chat", viewModel.uiState.value.activeSignature)
                assertEquals(
                    ConversationSignatureOverride.Custom("-- Custom Chat"),
                    SmsSignatureResolver.parseConversationOverride(db.appMetadataDao().getByKey(threadMetaKey)?.metadataValue),
                )

                // Golden Message Safety: received/stored message bodies are never altered
                assertTrue(
                    viewModel.uiState.value.messages
                        .none { it.sms.body.contains("-- Custom Chat") },
                )

                // Reset to Inherit -> deletes metadata key and falls back to per-SIM signature
                viewModel.setConversationSignatureOverride(ConversationSignatureOverride.Inherit)
                assertEquals(ConversationSignatureOverride.Inherit, viewModel.uiState.value.conversationSignatureOverride)
                assertNull(db.appMetadataDao().getByKey(threadMetaKey))
                assertEquals("-- Work SIM", viewModel.uiState.value.activeSignature)
            } finally {
                db.close()
            }
        }

    @Test
    fun conversationDetailsSheet_signatureControlSupportsAccessibleToggleAndCustomValidation() {
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+919820100001"),
                            messages = emptyList(),
                            selectedMessageId = null,
                            globalSignature = "-- Global Sig",
                            isSignatureEnabled = true,
                            conversationSignatureOverride = ConversationSignatureOverride.Inherit,
                        ),
                    onBackClick = {},
                )
            }
        }

        // Initial global signature preview is visible
        composeRule.onNodeWithTag("conversation_signature_preview").assertIsDisplayed()

        // Open Overflow -> Thread details & privacy
        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_details_and_privacy").performClick()

        val signatureRow = composeRule.onNodeWithTag("conversation_menu_signature")
        signatureRow.assertIsDisplayed()
        signatureRow.assertHeightIsAtLeast(48.dp)
        val rowDesc =
            signatureRow
                .fetchSemanticsNode()
                .config[SemanticsProperties.ContentDescription]
                .joinToString(" ")
        assertTrue("Expected TalkBack label for Signature, got: $rowDesc", rowDesc.contains("Signature"))
        assertTrue("Expected TalkBack label to include Default, got: $rowDesc", rowDesc.contains("Default"))

        // Open Signature override sheet and verify all 3 options have >= 48dp touch targets
        signatureRow.performClick()
        composeRule.onNodeWithTag("conversation_signature_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("signature_override_option_inherit").assertIsSelected().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("signature_override_option_disabled").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("signature_override_option_custom").assertHeightIsAtLeast(48.dp)

        // Choose Off for this chat -> signature preview disappears
        composeRule.onNodeWithTag("signature_override_option_disabled").performClick()
        composeRule.onNodeWithTag("conversation_signature_preview").assertDoesNotExist()

        // Re-open -> select Custom text -> blank save shows validation error -> valid save updates preview
        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_details_and_privacy").performClick()
        composeRule.onNodeWithTag("conversation_menu_signature").performClick()
        composeRule.onNodeWithTag("signature_override_option_custom").performClick()
        composeRule
            .onNodeWithTag("signature_override_save_button")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule
            .onNodeWithTag("signature_override_custom_error", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithTag("signature_override_custom_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("signature_override_custom_input").performTextInput("-- Family Chat")
        composeRule.onNodeWithTag("signature_override_save_button").performScrollTo().performClick()

        composeRule.onNodeWithTag("conversation_signature_preview").assertIsDisplayed()
    }

    private suspend fun seedShortCodeSignatureOverride(
        db: PrivateSmsDatabase,
        threadMetaKey: String,
    ) {
        val dao = db.appMetadataDao()
        dao.upsert(AppMetadataEntity(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L, 1_000L))
        dao.upsert(AppMetadataEntity(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "-- Global", 1_000L, 1_000L))
        dao.upsert(AppMetadataEntity(SmsSignatureResolver.simSignatureKey(1), "-- Work SIM", 1_000L, 1_000L))
        dao.upsert(
            AppMetadataEntity(
                threadMetaKey,
                SmsSignatureResolver.serializeConversationOverride(ConversationSignatureOverride.Disabled)!!,
                1_000L,
                1_000L,
            ),
        )
    }

    private fun buildConversationViewModel(
        context: Context,
        db: PrivateSmsDatabase,
        threadId: Long,
    ): LiveConversationViewModel {
        val simProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = true

                override fun getActiveSims(): List<ActiveSimSlot> = listOf(ActiveSimSlot(1, 0, "Work", "Carrier", isDefaultSms = true))

                override fun getDefaultSmsSubscriptionId(): Int = 1
            }
        return LiveConversationViewModel(
            scopedInboxRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined),
            telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(sampleMoveRuleThreadRecords(threadId), threadId),
            outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
            activeSimProvider = simProvider,
            appMetadataDao = db.appMetadataDao(),
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
        )
    }
}
