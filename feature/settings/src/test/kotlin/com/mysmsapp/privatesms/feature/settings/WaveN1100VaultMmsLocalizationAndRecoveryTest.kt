package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.net.Uri
import android.os.Build
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureDetails
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureReason
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale
import com.mysmsapp.privatesms.core.telephony.R as TelephonyR

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN1100VaultMmsLocalizationAndRecoveryTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun resolveVaultSmsFailureMessage_prefersLocalizedMmsFailureStateUnderNonEnglishLocale() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val frenchConfig = Configuration(baseContext.resources.configuration).apply { setLocale(Locale.FRENCH) }
        val frenchLocaleContext = baseContext.createConfigurationContext(frenchConfig)
        val frenchTranslated = "Piece jointe trop volumineuse pour l'operateur."
        val localizedContext =
            object : ContextWrapper(frenchLocaleContext) {
                override fun getResources(): Resources =
                    object : Resources(
                        frenchLocaleContext.resources.assets,
                        frenchLocaleContext.resources.displayMetrics,
                        frenchLocaleContext.resources.configuration,
                    ) {
                        override fun getString(id: Int): String =
                            if (id == TelephonyR.string.mms_error_payload_too_large_message) {
                                frenchTranslated
                            } else {
                                super.getString(id)
                            }
                    }
            }
        val mmsFailure = MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_TOO_LARGE_FOR_TRANSPORT)

        val resolved =
            resolveVaultSmsFailureMessage(
                context = localizedContext,
                details = SmsSendFailureDetails(reason = SmsSendFailureReason.GENERIC_FAILURE, resultCode = 1),
                fallbackReason = "RAW_ENGLISH_REASON",
                defaultMessage = "DEFAULT_FALLBACK",
                mmsFailureState = mmsFailure,
            )

        assertEquals(frenchTranslated, resolved)
        assertFalse(resolved.contains("RAW_ENGLISH_REASON"))
    }

    @Test
    fun mergeRestoredVaultDraft_replacesBlankDraftAndAppendsWithoutOverwritingUserText() {
        assertEquals("Original failed text", mergeRestoredVaultDraft(currentDraft = "", restoredBody = "Original failed text"))
        assertEquals("Original failed text", mergeRestoredVaultDraft(currentDraft = "   ", restoredBody = "Original failed text"))
        assertEquals(
            "In progress\nOriginal failed text",
            mergeRestoredVaultDraft(currentDraft = "In progress", restoredBody = "Original failed text"),
        )
        assertEquals(
            "Original failed text",
            mergeRestoredVaultDraft(currentDraft = "Original failed text", restoredBody = "Original failed text"),
        )
        assertEquals("Keep me", mergeRestoredVaultDraft(currentDraft = "Keep me", restoredBody = "   "))
    }

    @Test
    fun nonRetryableMmsFailure_preservesComposerDraftAndPendingAttachments_whileRetryableClearsThem() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val transientMessages = mutableListOf<String>()
        val nonRetryableError = MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_TOO_LARGE_FOR_TRANSPORT)
        val retryableError = MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_DATA_DISABLED)

        renderDraftPreservationScreen(
            nonRetryableError = nonRetryableError,
            retryableError = retryableError,
            transientMessages = transientMessages,
        )

        composeRule.onNodeWithTag("vault_item_401").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_composer_input").performTextInput("Keep this draft")
        composeRule.onNodeWithTag("vault_composer_attach_document_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule
                .onAllNodesWithText("contract.pdf", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithText("contract.pdf", substring = true).assertIsDisplayed()

        // First send fails with canRetry = false -> preserves draft text and staged attachment
        composeRule.onNodeWithTag("vault_composer_send_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) { transientMessages.size >= 1 }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_composer_input").assertTextContains("Keep this draft")
        composeRule.onNodeWithText("contract.pdf", substring = true).assertIsDisplayed()

        // Second send fails with canRetry = true -> clears draft text and staged attachment
        composeRule.onNodeWithTag("vault_composer_send_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) { transientMessages.size >= 2 }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Keep this draft").assertDoesNotExist()
        composeRule.onNodeWithText("contract.pdf", substring = true).assertDoesNotExist()

        assertEquals(
            listOf(
                MmsErrorMapper.localize(context, nonRetryableError).userMessage,
                MmsErrorMapper.localize(context, retryableError).userMessage,
            ),
            transientMessages,
        )
    }

    @Test
    fun nonRetryableFailedBubble_showsEditAndDeleteWith48dpTargets_restoresDraft_deletes_andHidesInMultiSelect() {
        val deletedIds = mutableListOf<Long>()
        var draft by mutableStateOf("")
        renderFailedBubbleRecoveryScreen(
            getDraft = { draft },
            onDraftChange = { draft = it },
            onDeleteFailedMessage = { deletedIds += it },
        )

        // Non-retryable bubble hides Retry and shows Edit in composer + Delete with >= 48dp touch targets
        composeRule.onNodeWithTag("vault_retry_btn_601").assertDoesNotExist()
        val editButtonNode = composeRule.onNodeWithTag("vault_edit_in_composer_btn_601")
        editButtonNode
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        val editContentDescriptions = editButtonNode.fetchSemanticsNode().config[SemanticsProperties.ContentDescription]
        assertTrue(
            "Edit in composer contentDescription must start with visible label 'Edit in composer', got $editContentDescriptions",
            editContentDescriptions.any { it.startsWith("Edit in composer") },
        )
        editButtonNode.performClick()
        composeRule.waitForIdle()
        assertEquals("Oversized caption", draft)

        // Tapping Edit in composer while draft has user text appends cleanly without overwriting
        draft = "User note"
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_edit_in_composer_btn_601").performClick()
        composeRule.waitForIdle()
        assertEquals("User note\nOversized caption", draft)

        composeRule
            .onNodeWithTag("vault_delete_failed_btn_601")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(601L), deletedIds)

        // Retryable bubble continues showing Retry and hides recovery buttons
        composeRule.onNodeWithTag("vault_retry_btn_602").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_edit_in_composer_btn_602").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_delete_failed_btn_602").assertDoesNotExist()

        // Multi-select mode hides bubble recovery buttons
        composeRule.onNodeWithTag("vault_thread_msg_bubble_601").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_edit_in_composer_btn_601").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_delete_failed_btn_601").assertDoesNotExist()
    }

    @Test
    fun nonRetryableFailedBubble_wrapsRecoveryButtonsWithoutClippingAt200PercentFontScale() {
        var draft by mutableStateOf("")
        renderFailedBubbleRecoveryScreen(
            getDraft = { draft },
            onDraftChange = { draft = it },
            onDeleteFailedMessage = {},
            fontScale = 2.0f,
            maxWidthDp = 320,
        )
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("private_vault_conversation_list")
            .performScrollToNode(hasTestTag("vault_thread_msg_601"))
        composeRule.waitForIdle()

        val containerBounds =
            composeRule
                .onNodeWithTag("vault_failed_recovery_actions_601", useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot
        val editNode = composeRule.onNodeWithTag("vault_edit_in_composer_btn_601")
        val deleteNode = composeRule.onNodeWithTag("vault_delete_failed_btn_601")

        editNode.assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        deleteNode.assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)

        val editBounds = editNode.fetchSemanticsNode().boundsInRoot
        val deleteBounds = deleteNode.fetchSemanticsNode().boundsInRoot
        assertTrue("Edit button must fit within recovery container width", editBounds.left >= containerBounds.left - 1f)
        assertTrue("Edit button must not clip past recovery container right", editBounds.right <= containerBounds.right + 1f)
        assertTrue("Delete button must fit within recovery container width", deleteBounds.left >= containerBounds.left - 1f)
        assertTrue("Delete button must not clip past recovery container right", deleteBounds.right <= containerBounds.right + 1f)
        assertFalse("Wrapped recovery buttons must not overlap", editBounds.overlaps(deleteBounds))
        assertTrue("Delete button should wrap cleanly below Edit button at 200% font scale", deleteBounds.top >= editBounds.bottom - 1f)
    }

    private fun renderDraftPreservationScreen(
        nonRetryableError: com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState,
        retryableError: com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState,
        transientMessages: MutableList<String>,
    ) {
        val pickedUri = Uri.parse("content://test/docs/contract.pdf")
        var attempt = 0
        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides fakeDocumentPickerRegistry(pickedUri)) {
                MySmsTheme {
                    PrivateVaultManagementScreen(
                        isUnlocked = true,
                        vaultMessages = listOf(mmsMeta(401L, 1_750_000_000_000L, "Earlier message")),
                        onNavigateBack = {},
                        onRequestBiometricUnlock = {},
                        onUnvaultMessageToInbox = {},
                        onMoveVaultMessageToTrash = {},
                        isDefaultSmsApp = true,
                        onObserveThreadSmsEnvelopes = { flowOf(emptyList()) },
                        onObserveThreadMmsPdus = { flowOf(emptyList()) },
                        attachmentUriLoader = fakePdfLoader(),
                        onSendVaultMmsReply = { _, _, _, _ ->
                            attempt += 1
                            if (attempt == 1) {
                                OutboundSmsResult.Failed(
                                    failedUris = listOf(Uri.parse("privatevault://mms/501")),
                                    reason = "RAW_NON_RETRYABLE",
                                    mmsFailureState = nonRetryableError,
                                )
                            } else {
                                OutboundSmsResult.Failed(
                                    failedUris = listOf(Uri.parse("privatevault://mms/502")),
                                    reason = "RAW_RETRYABLE",
                                    mmsFailureState = retryableError,
                                )
                            }
                        },
                        onShowTransientMessage = { transientMessages += it },
                    )
                }
            }
        }
    }

    private fun renderFailedBubbleRecoveryScreen(
        getDraft: () -> String,
        onDraftChange: (String) -> Unit,
        onDeleteFailedMessage: (Long) -> Unit,
        fontScale: Float = 1.0f,
        maxWidthDp: Int? = null,
    ) {
        val nonRetryableItem =
            PrivateVaultConversationItem(
                meta = mmsMeta(601L, 1_750_000_000_000L, "Oversized caption"),
                bodyText = "Oversized caption",
                isOutbound = true,
                sendStatus = VaultMessageSendStatus.FAILED,
                mmsFailureState = MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_TOO_LARGE_FOR_TRANSPORT),
            )
        val retryableItem =
            PrivateVaultConversationItem(
                meta = mmsMeta(602L, 1_750_000_060_000L, "Retryable caption"),
                bodyText = "Retryable caption",
                isOutbound = true,
                sendStatus = VaultMessageSendStatus.FAILED,
                mmsFailureState = MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_DATA_DISABLED),
            )
        val thread =
            PrivateVaultThreadSummary(
                threadKey = "thread:20",
                threadId = 20L,
                address = "+15551112222",
                normalizedAddress = "+15551112222",
                displayTitle = "Alice Vance",
                latestMessage = retryableItem.meta,
                messages = listOf(nonRetryableItem.meta, retryableItem.meta),
                replyAddress = "+15551112222",
            )
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                MySmsTheme {
                    val containerModifier = if (maxWidthDp != null) Modifier.width(maxWidthDp.dp) else Modifier
                    Box(modifier = containerModifier) {
                        PrivateVaultConversationScreen(
                            thread = thread,
                            messages = listOf(nonRetryableItem, retryableItem),
                            isLoading = false,
                            draftText = getDraft(),
                            onDraftChange = onDraftChange,
                            isDefaultSmsApp = true,
                            activeSims = emptyList(),
                            selectedSubId = -1,
                            onSelectSim = {},
                            isSending = false,
                            retryingMessageIds = emptySet(),
                            onSendReply = {},
                            onRetryFailedMessage = {},
                            onDeleteFailedMessage = onDeleteFailedMessage,
                            onOpenMessageDetails = {},
                            onNavigateBack = {},
                        )
                    }
                }
            }
        }
    }

    private fun mmsMeta(
        id: Long,
        timestampMillis: Long,
        preview: String,
    ): MessageMetaRecord =
        MessageMetaRecord(
            messageMetaId = id,
            threadId = 20L,
            address = "+15551112222",
            protocol = MessageProtocol.MMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = timestampMillis,
            isRead = true,
            displayTitle = "Alice Vance",
            previewSummary = preview,
            attachmentCount = 1,
            mmsPhotoCount = 1,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
            isOutbound = true,
        )

    private fun fakeDocumentPickerRegistry(pickedUri: Uri): ActivityResultRegistryOwner =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry =
                object : ActivityResultRegistry() {
                    override fun <I : Any?, O : Any?> onLaunch(
                        requestCode: Int,
                        contract: ActivityResultContract<I, O>,
                        input: I,
                        options: ActivityOptionsCompat?,
                    ) {
                        dispatchResult(requestCode, pickedUri)
                    }
                }
        }

    private fun fakePdfLoader(): MmsAttachmentUriLoader =
        object : MmsAttachmentUriLoader {
            override fun inspectUri(uri: Uri): DraftMmsAttachment =
                DraftMmsAttachment(
                    uri = uri.toString(),
                    contentType = "application/pdf",
                    displayName = "contract.pdf",
                    sizeBytes = 1024L,
                )

            override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                MmsAttachmentInput(
                    contentType = "application/pdf",
                    bytes = "%PDF-1.4\n%%EOF".toByteArray(),
                    filename = "contract.pdf",
                )
        }
}
