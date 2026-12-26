package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ConversationSignatureOverride
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.component.UnsavedChangesDiscardDialogTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

    @Test
    fun conversationScreen_hideSuppressesCustomOverrideOmitsOnSendAndSaveResetsSessionHide(): Unit =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val threadId = 568L
                val sender = "+919820100088"
                seedCustomSignatureOverride(db = db, threadId = threadId, sender = sender, customText = "-- VIP Chat")

                val custodyHandler = mockk<OutboundSmsCustodyHandler>(relaxed = true)
                val viewModel =
                    buildConversationViewModel(
                        context = context,
                        db = db,
                        threadId = threadId,
                        outboundSmsCustodyHandler = custodyHandler,
                    )
                viewModel.bindConversation(senderAddress = sender, threadId = threadId)
                assertEquals("-- VIP Chat", viewModel.uiState.value.activeSignature)

                composeRule.setContent {
                    val uiState by viewModel.uiState.collectAsState()
                    MySmsTheme {
                        ConversationMoveRuleScreen(
                            state = uiState,
                            onBackClick = {},
                            onToggleSignatureEnabled = viewModel::setSignatureEnabled,
                        )
                    }
                }

                composeRule.onNodeWithTag("conversation_signature_preview").assertIsDisplayed()
                composeRule
                    .onNodeWithTag("conversation_signature_hide_button")
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                    .performClick()
                composeRule.waitForIdle()

                assertTrue(viewModel.uiState.value.isSignatureHiddenForSession)
                assertTrue(viewModel.uiState.value.isSignatureEnabled)
                assertNull(viewModel.uiState.value.activeSignature)
                composeRule.onNodeWithTag("conversation_signature_preview").assertDoesNotExist()

                viewModel.onReplyDraftChanged("On my way")
                viewModel.onSendReply()
                coVerify {
                    custodyHandler.sendAndPersistSmsSuspend(
                        recipients = listOf(sender),
                        body = "On my way",
                        subId = 1,
                        timestampEpochMs = any(),
                    )
                }

                viewModel.setConversationSignatureOverride(ConversationSignatureOverride.Custom("-- Updated VIP"))
                composeRule.waitForIdle()
                assertFalse(viewModel.uiState.value.isSignatureHiddenForSession)
                assertEquals("-- Updated VIP", viewModel.uiState.value.activeSignature)
                composeRule.onNodeWithTag("conversation_signature_preview").assertIsDisplayed()
            } finally {
                db.close()
            }
        }

    private suspend fun seedCustomSignatureOverride(
        db: PrivateSmsDatabase,
        threadId: Long,
        sender: String,
        customText: String,
    ) {
        val canonicalKey = PerThreadNotificationChannelManager.canonicalThreadKey(threadId, sender)!!
        val threadMetaKey = SmsSignatureResolver.threadSignatureKey(canonicalKey)
        val dao = db.appMetadataDao()
        dao.upsert(AppMetadataEntity(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L, 1_000L))
        dao.upsert(AppMetadataEntity(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "-- Global", 1_000L, 1_000L))
        dao.upsert(
            AppMetadataEntity(
                threadMetaKey,
                SmsSignatureResolver.serializeConversationOverride(ConversationSignatureOverride.Custom(customText))!!,
                1_000L,
                1_000L,
            ),
        )
    }

    @Test
    fun signatureOverrideSheet_displaysResolvedDefaultPreviewAndNoneActiveFallback() {
        composeRule.setContent {
            MySmsTheme {
                ConversationSignatureOverrideSheet(
                    selectedOverride = ConversationSignatureOverride.Inherit,
                    resolvedDefaultSignature = "-- Work SIM",
                    onSelectOverride = {},
                    onDismiss = {},
                )
            }
        }

        val inheritRow = composeRule.onNodeWithTag("signature_override_option_inherit")
        inheritRow.assertIsDisplayed()
        inheritRow.assertHeightIsAtLeast(48.dp)
        val rowDesc =
            inheritRow
                .fetchSemanticsNode()
                .config[SemanticsProperties.ContentDescription]
                .joinToString(" ")
        assertTrue("Expected resolved default signature in Inherit row, got: $rowDesc", rowDesc.contains("-- Work SIM"))
    }

    @Test
    fun signatureOverrideSheet_displaysNoneActiveWhenNoDefaultSignatureExists() {
        composeRule.setContent {
            MySmsTheme {
                ConversationSignatureOverrideSheet(
                    selectedOverride = ConversationSignatureOverride.Inherit,
                    resolvedDefaultSignature = null,
                    onSelectOverride = {},
                    onDismiss = {},
                )
            }
        }

        val inheritRow = composeRule.onNodeWithTag("signature_override_option_inherit")
        inheritRow.assertIsDisplayed()
        val rowDesc =
            inheritRow
                .fetchSemanticsNode()
                .config[SemanticsProperties.ContentDescription]
                .joinToString(" ")
        assertTrue("Expected none-active label in Inherit row, got: $rowDesc", rowDesc.contains("No default signature active"))
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun signatureOverrideSheet_guardsUnsavedCustomTextOnCancelDismissInheritAndOff() {
        val selectedOverrides = mutableListOf<ConversationSignatureOverride>()
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                ConversationSignatureOverrideSheet(
                    selectedOverride = ConversationSignatureOverride.Inherit,
                    resolvedDefaultSignature = "-- Global",
                    onSelectOverride = { selectedOverrides += it },
                    onDismiss = { dismissCount += 1 },
                )
            }
        }

        // Switch to Custom and type unsaved text
        composeRule.onNodeWithTag("signature_override_option_custom").performClick()
        composeRule.onNodeWithTag("signature_override_custom_input").performScrollTo().performTextInput("-- Draft Sig")

        // Cancel triggers discard dialog; Keep editing preserves text and keeps sheet open
        composeRule.onNodeWithTag("signature_override_cancel_button").performScrollTo().performClick()
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DISMISS_BUTTON).performClick()
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DIALOG).assertDoesNotExist()
        assertEquals(0, dismissCount)
        composeRule.onNodeWithTag("signature_override_custom_input").assertTextContains("-- Draft Sig")

        // Dismiss request (Escape/Back) triggers discard dialog; Keep editing preserves text
        composeRule.onNodeWithTag("conversation_signature_sheet").performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DISMISS_BUTTON).performClick()
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DIALOG).assertDoesNotExist()
        assertEquals(0, dismissCount)
        composeRule.onNodeWithTag("signature_override_custom_input").assertTextContains("-- Draft Sig")

        // Tapping Inherit while dirty triggers discard dialog; Keep editing preserves text
        composeRule.onNodeWithTag("signature_override_option_inherit").performScrollTo().performClick()
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DISMISS_BUTTON).performClick()
        assertTrue(selectedOverrides.isEmpty())
        assertEquals(0, dismissCount)

        // Tapping Off while dirty triggers discard dialog; Confirm discard selects Disabled and dismisses
        composeRule.onNodeWithTag("signature_override_option_disabled").performScrollTo().performClick()
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.CONFIRM_BUTTON).performClick()
        assertEquals(listOf(ConversationSignatureOverride.Disabled), selectedOverrides)
        assertEquals(1, dismissCount)
    }

    @Test
    fun liveConversationViewModel_rollsBackOverrideAndSetsErrorFeedbackWhenDaoWriteFails() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val threadId = 569L
                val sender = "+919820100099"
                val failingDao = mockk<AppMetadataDao>(relaxed = true)
                coEvery { failingDao.getByKey(any()) } returns null
                coEvery { failingDao.getByKeys(any()) } returns emptyList()
                coEvery { failingDao.upsertValue(any(), any(), any()) } throws IllegalStateException("disk full")
                coEvery { failingDao.deleteByKey(any()) } throws IllegalStateException("disk full")

                val viewModel =
                    buildConversationViewModel(
                        context = context,
                        db = db,
                        threadId = threadId,
                        appMetadataDao = failingDao,
                    )
                viewModel.bindConversation(senderAddress = sender, threadId = threadId)
                assertEquals(ConversationSignatureOverride.Inherit, viewModel.uiState.value.conversationSignatureOverride)

                // Hide for session first so we verify rollback restores isSignatureHiddenForSession too
                viewModel.setSignatureEnabled(false)
                assertTrue(viewModel.uiState.value.isSignatureHiddenForSession)

                viewModel.setConversationSignatureOverride(ConversationSignatureOverride.Custom("-- Fails"))
                assertEquals(ConversationSignatureOverride.Inherit, viewModel.uiState.value.conversationSignatureOverride)
                assertTrue(viewModel.uiState.value.isSignatureHiddenForSession)
                val upsertError = viewModel.uiState.value.actionFeedbackMessage
                assertNotNull(upsertError)
                assertTrue(
                    "Expected error feedback on upsert failure, got: $upsertError",
                    upsertError!!.contains("Couldn't save signature", ignoreCase = true),
                )

                // Delete failure also rolls back and reports error
                viewModel.setConversationSignatureOverride(ConversationSignatureOverride.Inherit)
                assertEquals(ConversationSignatureOverride.Inherit, viewModel.uiState.value.conversationSignatureOverride)
                val deleteError = viewModel.uiState.value.actionFeedbackMessage
                assertNotNull(deleteError)
                assertTrue(
                    "Expected error feedback on delete failure, got: $deleteError",
                    deleteError!!.contains("Couldn't save signature", ignoreCase = true),
                )
            } finally {
                db.close()
            }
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
        outboundSmsCustodyHandler: OutboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
        appMetadataDao: AppMetadataDao = db.appMetadataDao(),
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
            outboundSmsCustodyHandler = outboundSmsCustodyHandler,
            activeSimProvider = simProvider,
            appMetadataDao = appMetadataDao,
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
        )
    }
}
