package com.mysmsapp.privatesms.feature.settings

import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalProvidableLocaleList
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.designsystem.component.JUMP_TO_LATEST_ANNOUNCEMENT_THROTTLE_MS
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import androidx.compose.ui.text.intl.LocaleList as ComposeLocaleList
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

@Suppress("LargeClass", "TooManyFunctions")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class PrivateVaultConversationThreadsUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        onPrivateVaultConversationBubbleComposedForTest = null
        onGroupVaultMessagesByThreadInvokedForTest = null
    }

    private val inboundAlice =
        MessageMetaRecord(
            messageMetaId = 101L,
            threadId = 10L,
            address = "+15551112222",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = 1_750_000_000_000L,
            isRead = true,
            displayTitle = "Alice Vance",
            previewSummary = "Are we still meeting?",
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
            isOutbound = false,
        )

    private val outboundAlice =
        MessageMetaRecord(
            messageMetaId = 102L,
            threadId = 10L,
            address = "+15551112222",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = 1_750_000_060_000L,
            isRead = true,
            displayTitle = "Alice Vance",
            previewSummary = "Yes, see you at 8pm",
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
            isOutbound = true,
        )

    private val mmsBob =
        MessageMetaRecord(
            messageMetaId = 201L,
            threadId = 20L,
            address = "+15553334444",
            protocol = MessageProtocol.MMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = 1_750_000_030_000L,
            isRead = true,
            displayTitle = "Bob Legal",
            previewSummary = "Signed contract attached",
            attachmentCount = 1,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
            isOutbound = false,
        )

    @Test
    fun privateVaultHome_groupsMessagesByThreadWithCountPreviewAndBulkSelection() {
        val unvaultedBatches = mutableListOf<List<Long>>()

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    vaultMessages = listOf(inboundAlice, outboundAlice, mmsBob),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = { unvaultedBatches.add(listOf(it)) },
                    onMoveVaultMessageToTrash = {},
                    onUnvaultMessagesToInbox = { unvaultedBatches.add(it) },
                )
            }
        }

        // Alice's 2 messages are grouped into a single thread row keyed by latest messageMetaId (102)
        waitForTagDisplayed("vault_item_102")
        composeRule.onNodeWithTag("vault_item_101").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_thread_count_102", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("2 messages", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Yes, see you at 8pm", useUnmergedTree = true).assertIsDisplayed()

        // Bob's thread shows 1 message
        composeRule.onNodeWithTag("vault_item_201").assertIsDisplayed()
        composeRule.onNodeWithText("1 message", useUnmergedTree = true).assertIsDisplayed()

        // Selecting Alice's thread opens cleartext confirmation before unvaulting all messages in the thread
        composeRule.onNodeWithTag("unvault_btn_102").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_cleartext_unvault_dialog").assertIsDisplayed()
        assertEquals(emptyList<List<Long>>(), unvaultedBatches)
        composeRule.onNodeWithTag("private_vault_cleartext_unvault_confirm_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf(101L, 102L)), unvaultedBatches)
    }

    @Suppress("LongMethod")
    @Test
    fun tappingThread_opensFullScreenConversation_withStatusesAttachmentsAndRetry() {
        val retriedIds = mutableListOf<Long>()
        val envelopes =
            listOf(
                ArchivedSmsEnvelopeEntity(
                    messageMetaId = 101L,
                    originalProviderId = 9001L,
                    originalThreadId = 10L,
                    address = "+15551112222",
                    body = "Are we still meeting?",
                    dateMillis = 1_750_000_000_000L,
                    dateSentMillis = 1_750_000_000_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    read = true,
                    seen = true,
                    status = Telephony.Sms.STATUS_NONE,
                    subject = null,
                    serviceCenter = null,
                    protocolId = null,
                    replyPathPresent = false,
                    locked = false,
                    subId = 1,
                    errorCode = 0,
                    creator = null,
                    person = null,
                ),
                ArchivedSmsEnvelopeEntity(
                    messageMetaId = 102L,
                    originalProviderId = 0L,
                    originalThreadId = 10L,
                    address = "+15551112222",
                    body = "Yes, see you at 8pm",
                    dateMillis = 1_750_000_060_000L,
                    dateSentMillis = 0L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_FAILED,
                    read = true,
                    seen = true,
                    status = Telephony.Sms.STATUS_NONE,
                    subject = null,
                    serviceCenter = null,
                    protocolId = null,
                    replyPathPresent = false,
                    locked = false,
                    subId = 1,
                    errorCode = 1,
                    creator = null,
                    person = null,
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    vaultMessages = listOf(inboundAlice, outboundAlice),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                    isDefaultSmsApp = true,
                    onObserveThreadSmsEnvelopes = { flowOf(envelopes) },
                    onRetryVaultReply = { id, _ ->
                        retriedIds += id
                        OutboundSmsResult.Sent(listOf(Uri.parse("privatevault://sms/$id")), resolvedSubId = 1)
                    },
                )
            }
        }

        waitForTagDisplayed("vault_item_102")
        composeRule.onNodeWithTag("vault_item_102").performClick()
        waitForTagDisplayed("private_vault_conversation_screen")
        waitForTagDisplayed("vault_thread_msg_101")
        waitForTagDisplayed("vault_thread_msg_102")
        composeRule.onNodeWithText("Failed to send").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_retry_btn_102").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(102L), retriedIds)
    }

    @Test
    fun inlineReplyComposer_simSelectionCharCounterSendAndDefaultSmsRoleGuard() {
        var isDefaultSms by mutableStateOf(true)
        val sentPayloads = mutableListOf<Triple<Long, String, Int>>()
        val sims =
            listOf(
                ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Alpha", displayName = "SIM 1", isDefaultSms = true),
                ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, carrierName = "Beta", displayName = "SIM 2", isDefaultSms = false),
            )

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    vaultMessages = listOf(inboundAlice),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                    isDefaultSmsApp = isDefaultSms,
                    activeSims = sims,
                    defaultSmsSubId = 1,
                    onSendVaultReply = { thread, body, subId ->
                        sentPayloads += Triple(thread.threadId, body, subId)
                        OutboundSmsResult.Sent(listOf(Uri.parse("privatevault://sms/500")), resolvedSubId = subId)
                    },
                )
            }
        }

        waitForTagDisplayed("vault_item_101")
        composeRule.onNodeWithTag("vault_item_101").performClick()
        waitForTagDisplayed("vault_composer_send_btn")

        // Send disabled while blank
        composeRule.onNodeWithTag("vault_composer_send_btn").assertIsNotEnabled()

        // Select SIM 2 and type reply
        composeRule.onNodeWithTag("vault_sim_chip_2").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("vault_composer_input").performTextInput("Private reply via SIM 2")
        composeRule.waitForIdle()

        // Character counter appears and Send becomes enabled
        composeRule.onNodeWithTag("vault_composer_char_counter").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_composer_send_btn").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(Triple(10L, "Private reply via SIM 2", 2)), sentPayloads)

        // When default SMS role is missing, banner is shown and Send is disabled
        isDefaultSms = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_composer_default_sms_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_composer_send_btn").assertIsNotEnabled()
    }

    @Test
    fun lockingOrDecoyMode_clearsComposerDraftAndClosesPrivateThreadView() {
        var unlocked by mutableStateOf(true)
        var decoy by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = unlocked,
                    isDecoyMode = decoy,
                    vaultMessages = listOf(inboundAlice),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                )
            }
        }

        waitForTagDisplayed("vault_item_101")
        composeRule.onNodeWithTag("vault_item_101").performClick()
        waitForTagDisplayed("vault_composer_input")
        composeRule.onNodeWithTag("vault_composer_input").performTextInput("Unsaved secret draft")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Unsaved secret draft").assertIsDisplayed()

        // Locking clears draft and closes conversation screen
        unlocked = false
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("private_vault_conversation_screen").fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag("private_vault_conversation_screen").assertDoesNotExist()
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").assertIsDisplayed()

        // Re-unlocking returns to thread list, and re-opening thread has empty draft
        unlocked = true
        waitForTagDisplayed("vault_item_101")
        composeRule.onNodeWithTag("vault_item_101").performClick()
        waitForTagDisplayed("private_vault_conversation_screen")
        composeRule.onNodeWithText("Unsaved secret draft").assertDoesNotExist()

        // Switching to decoy mode also clears draft and closes conversation screen
        composeRule.onNodeWithTag("vault_composer_input").performTextInput("Decoy draft")
        composeRule.waitForIdle()
        decoy = true
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("private_vault_conversation_screen").fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag("private_vault_conversation_screen").assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_empty_state").assertIsDisplayed()
    }

    private val sampleAliceThread
        get() =
            PrivateVaultThreadSummary(
                threadKey = "thread:10",
                threadId = 10L,
                address = inboundAlice.address,
                normalizedAddress = inboundAlice.address,
                displayTitle = inboundAlice.displayTitle,
                latestMessage = outboundAlice,
                messages = listOf(inboundAlice, outboundAlice),
            )

    @Test
    fun simSelectorChips_exposeSelectableGroupAndRadioButtonRole() {
        val sims =
            listOf(
                ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Alpha", displayName = "SIM 1", isDefaultSms = true),
                ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, carrierName = "Beta", displayName = "SIM 2", isDefaultSms = false),
            )
        var selectedSubId by mutableStateOf(1)

        composeRule.setContent {
            MySmsTheme {
                RenderConversation(
                    messages = listOf(PrivateVaultConversationItem(meta = inboundAlice, bodyText = "Hello")),
                    activeSims = sims,
                    selectedSubId = selectedSubId,
                    onSelectSim = { selectedSubId = it },
                )
            }
        }

        composeRule
            .onNodeWithTag("vault_composer_sim_selector")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
        composeRule
            .onNodeWithTag("vault_sim_chip_1")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
        composeRule
            .onNodeWithTag("vault_sim_chip_2")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_sim_chip_2").assertIsSelected()
        composeRule.onNodeWithTag("vault_sim_chip_1").assertIsNotSelected()
    }

    @Test
    fun emptyMessageFallbackText_rendersAtFullOpacity() {
        var expectedOutboundColor = Color.Unspecified
        var expectedFailedColor = Color.Unspecified
        val emptyOutbound =
            PrivateVaultConversationItem(
                meta = outboundAlice.copy(messageMetaId = 301L),
                bodyText = "",
                isOutbound = true,
                sendStatus = VaultMessageSendStatus.SENT,
            )
        val emptyFailed =
            PrivateVaultConversationItem(
                meta = outboundAlice.copy(messageMetaId = 302L),
                bodyText = "",
                isOutbound = true,
                sendStatus = VaultMessageSendStatus.FAILED,
            )

        composeRule.setContent {
            MySmsTheme {
                expectedOutboundColor = MaterialTheme.colorScheme.onPrimaryContainer
                expectedFailedColor = MaterialTheme.colorScheme.onErrorContainer
                RenderConversation(messages = listOf(emptyOutbound, emptyFailed))
            }
        }

        val fallbackText = RuntimeEnvironment.getApplication().getString(R.string.private_vault_reader_no_text)
        val outboundColor =
            composeRule
                .onNode(
                    hasText(fallbackText) and hasAnyAncestor(hasTestTag("vault_thread_msg_301")),
                    useUnmergedTree = true,
                ).textColor()
        val failedColor =
            composeRule
                .onNode(
                    hasText(fallbackText) and hasAnyAncestor(hasTestTag("vault_thread_msg_302")),
                    useUnmergedTree = true,
                ).textColor()
        assertEquals(1f, outboundColor.alpha, 0.001f)
        assertEquals(expectedOutboundColor, outboundColor)
        assertEquals(1f, failedColor.alpha, 0.001f)
        assertEquals(expectedFailedColor, failedColor)
    }

    @Test
    fun perMessageActions_includeSenderAndTimestampContextAndPreserveLabelInName() {
        val context = RuntimeEnvironment.getApplication()
        val inboundUnnamed =
            inboundAlice.copy(
                messageMetaId = 401L,
                displayTitle = "",
                address = "+15559990000",
                timestampMillis = 1_750_000_010_000L,
            )
        val messages =
            listOf(
                PrivateVaultConversationItem(meta = inboundAlice, bodyText = "Are we still meeting?"),
                PrivateVaultConversationItem(meta = inboundUnnamed, bodyText = "No display title"),
                PrivateVaultConversationItem(
                    meta = outboundAlice,
                    bodyText = "Failed reply",
                    isOutbound = true,
                    sendStatus = VaultMessageSendStatus.FAILED,
                ),
            )
        var retryingIds by mutableStateOf(emptySet<Long>())

        composeRule.setContent {
            MySmsTheme {
                RenderConversation(messages = messages, retryingMessageIds = retryingIds)
            }
        }

        val inboundTime = formatVaultReaderTimestamp(context, inboundAlice.timestampMillis)
        val unnamedTime = formatVaultReaderTimestamp(context, inboundUnnamed.timestampMillis)
        val outboundTime = formatVaultReaderTimestamp(context, outboundAlice.timestampMillis)

        assertEquals(
            context.getString(R.string.private_vault_msg_details_cd_format, "Alice Vance", inboundTime),
            composeRule.onNodeWithTag("vault_msg_details_btn_101").contentDescriptionText(),
        )
        assertEquals(
            context.getString(R.string.private_vault_msg_details_cd_format, "+15559990000", unnamedTime),
            composeRule.onNodeWithTag("vault_msg_details_btn_401").contentDescriptionText(),
        )
        assertEquals(
            context.getString(R.string.private_vault_msg_details_cd_format, "You", outboundTime),
            composeRule.onNodeWithTag("vault_msg_details_btn_102").contentDescriptionText(),
        )

        val retryCd = composeRule.onNodeWithTag("vault_retry_btn_102").contentDescriptionText()
        assertTrue("Expected Retry Label in Name prefix, got: $retryCd", retryCd.startsWith("Retry"))
        assertTrue("Expected sender 'You' in retry description, got: $retryCd", retryCd.contains("You"))
        assertTrue("Expected timestamp '$outboundTime' in retry description, got: $retryCd", retryCd.contains(outboundTime))

        retryingIds = setOf(102L)
        composeRule.waitForIdle()

        val retryingCd = composeRule.onNodeWithTag("vault_retry_btn_102").contentDescriptionText()
        assertTrue("Expected Retrying… Label in Name prefix, got: $retryingCd", retryingCd.startsWith("Retrying…"))
        assertTrue("Expected sender 'You' in retrying description, got: $retryingCd", retryingCd.contains("You"))
        assertTrue("Expected timestamp '$outboundTime' in retrying description, got: $retryingCd", retryingCd.contains(outboundTime))
    }

    @Test
    fun privateVaultThreadRow_wrapsLongTitleWithoutEllipsisOrOverlapAt320dpAnd200PercentScale() {
        val longTitle = "Dr. Elizabeth Montgomery-Worthington III"
        val longTitleMessage =
            inboundAlice.copy(
                messageMetaId = 301L,
                threadId = 30L,
                displayTitle = longTitle,
                previewSummary = "Confidential medical summary",
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp).testTag("vault_narrow_container")) {
                        PrivateVaultManagementScreen(
                            isUnlocked = true,
                            vaultMessages = listOf(longTitleMessage),
                            onNavigateBack = {},
                            onRequestBiometricUnlock = {},
                            onUnvaultMessageToInbox = {},
                            onMoveVaultMessageToTrash = {},
                        )
                    }
                }
            }
        }
        waitForTagDisplayed("vault_item_301")

        val titleNode = composeRule.onNodeWithText(longTitle, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()
        val countNode = composeRule.onNodeWithTag("vault_thread_count_301", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()
        val containerBounds = composeRule.onNodeWithTag("vault_narrow_container").fetchSemanticsNode().boundsInRoot

        val layoutResults = mutableListOf<TextLayoutResult>()
        val getTextLayoutAction = requireNotNull(titleNode.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action)
        getTextLayoutAction.invoke(layoutResults)
        val layoutResult = layoutResults.single()
        assertFalse("Expected title without visual overflow at 320dp/200%", layoutResult.hasVisualOverflow)
        assertFalse("Expected title not ellipsized at 320dp/200%", layoutResult.isLineEllipsized(layoutResult.lineCount - 1))
        assertTrue("Expected title to wrap across multiple lines (${layoutResult.lineCount})", layoutResult.lineCount >= 2)

        val titleBounds = titleNode.boundsInRoot
        val countBounds = countNode.boundsInRoot
        assertTrue(
            "Expected title and count not to overlap (title=$titleBounds, count=$countBounds)",
            countBounds.top >= titleBounds.bottom - 1f || countBounds.left >= titleBounds.right - 1f,
        )
        assertTrue(
            "Expected title and count within 320dp container (container=$containerBounds, title=$titleBounds, count=$countBounds)",
            titleBounds.right <= containerBounds.right + 1f && countBounds.right <= containerBounds.right + 1f,
        )
    }

    @Test
    fun openingThread_gatesDisplayBehindLoadingUntilHydratedAndPreservesCache() {
        val envelopesFlow = MutableSharedFlow<List<ArchivedSmsEnvelopeEntity>>(replay = 1)
        val deferredById = listOf(101L, 102L, 103L).associateWith { CompletableDeferred<VaultArchivedMessageContent>() }
        val decryptedIds = mutableListOf<Long>()
        var vaultMessages by mutableStateOf(
            listOf(
                inboundAlice.copy(previewSummary = "Truncated preview 101"),
                outboundAlice.copy(previewSummary = "Truncated preview 102"),
            ),
        )
        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    vaultMessages = vaultMessages,
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                    onObserveThreadSmsEnvelopes = { envelopesFlow },
                    onLoadReaderContent = { msg ->
                        decryptedIds += msg.messageMetaId
                        deferredById.getValue(msg.messageMetaId).await()
                    },
                )
            }
        }
        waitForTagDisplayed("vault_item_102")
        composeRule.onNodeWithTag("vault_item_102").performClick()
        waitForTagDisplayed("private_vault_conversation_loading")
        composeRule.onNodeWithTag("vault_thread_msg_101").assertDoesNotExist()
        composeRule.onNodeWithText("Truncated preview 102").assertDoesNotExist()

        envelopesFlow.tryEmit(listOf(sampleSmsEnvelope(102L, "Full decrypted outbound 102", Telephony.Sms.MESSAGE_TYPE_FAILED)))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_conversation_loading").assertIsDisplayed()

        deferredById.getValue(101L).complete(sampleReaderContent(101L, "Full decrypted inbound 101"))
        deferredById.getValue(102L).complete(sampleReaderContent(102L, "Full decrypted outbound 102"))
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("private_vault_conversation_loading").fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag("private_vault_conversation_loading").assertDoesNotExist()
        composeRule.onNodeWithText("Full decrypted inbound 101").assertIsDisplayed()
        composeRule.onNodeWithText("Full decrypted outbound 102").assertIsDisplayed()
        composeRule.onNodeWithText("Failed to send").assertIsDisplayed()
        assertEquals(listOf(101L, 102L), decryptedIds)

        vaultMessages = vaultMessages + inboundAlice.copy(messageMetaId = 103L, timestampMillis = 1_750_000_120_000L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_conversation_loading").assertDoesNotExist()
        composeRule.onNodeWithText("Full decrypted inbound 101").assertIsDisplayed()

        deferredById.getValue(103L).complete(sampleReaderContent(103L, "Full decrypted arrival 103"))
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("Full decrypted arrival 103").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Full decrypted arrival 103").assertIsDisplayed()
        assertEquals(listOf(101L, 102L, 103L), decryptedIds)
    }

    @Test
    fun multiMessageThread_opensAnchoredAtBottomInReverseLayoutWithoutJumpButton() {
        val messages = sampleConversationMessages(count = 20)

        composeRule.setContent {
            MySmsTheme {
                RenderConversation(messages = messages)
            }
        }
        composeRule.waitForIdle()

        val newestBounds =
            composeRule
                .onNodeWithTag("vault_thread_msg_20")
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val prevBounds =
            composeRule
                .onNodeWithTag("vault_thread_msg_19")
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue(
            "Expected newer bubble (20) below older bubble (19) (prev=$prevBounds, newest=$newestBounds)",
            prevBounds.bottom <= newestBounds.top + 1f,
        )
        composeRule.onNodeWithTag("vault_thread_msg_1").assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_jump_to_latest_button").assertDoesNotExist()
    }

    @Test
    fun scrolledUpConversation_preservesPositionOnInboundArrivalAndJumpToLatestReturnsToBottom() {
        val context = RuntimeEnvironment.getApplication()
        var messages by mutableStateOf(sampleConversationMessages(count = 20))

        composeRule.setContent {
            MySmsTheme {
                RenderConversation(messages = messages)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("private_vault_conversation_list").performScrollToIndex(15)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_thread_msg_20").assertDoesNotExist()
        composeRule
            .onNodeWithTag("private_vault_jump_to_latest_button")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertContentDescriptionEquals(context.getString(R.string.private_vault_jump_to_latest_cd))

        val incoming = sampleConversationMessage(id = 21L, isOutbound = false, body = "Fresh inbound arrival 21")
        messages = messages + incoming
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_thread_msg_21").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_thread_msg_5").assertIsDisplayed()
        composeRule.onNodeWithTag("private_vault_jump_to_latest_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_thread_msg_21").assertIsDisplayed()
        composeRule.onNodeWithTag("private_vault_jump_to_latest_button").assertDoesNotExist()
    }

    @Test
    fun sendingReplyWhileScrolledUp_scrollsToLatestMessage() {
        var messages by mutableStateOf(sampleConversationMessages(count = 20))
        var draft by mutableStateOf("Outbound reply 21")

        composeRule.setContent {
            MySmsTheme {
                RenderConversation(
                    messages = messages,
                    draftText = draft,
                    onDraftChange = { draft = it },
                    onSendReply = {
                        messages = messages + sampleConversationMessage(id = 21L, isOutbound = true, body = draft)
                        draft = ""
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("private_vault_conversation_list").performScrollToIndex(15)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_thread_msg_20").assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_jump_to_latest_button").assertIsDisplayed()

        composeRule.onNodeWithTag("vault_composer_send_btn").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_thread_msg_21").assertIsDisplayed()
        composeRule.onNodeWithTag("private_vault_jump_to_latest_button").assertDoesNotExist()
    }

    @Test
    fun scrolledUpConversation_jumpToLatestBadgeTracksInboundArrivalsAndResetsOnClick() {
        val context = RuntimeEnvironment.getApplication()
        var messages by mutableStateOf(sampleConversationMessages(count = 20))

        composeRule.setContent {
            MySmsTheme {
                RenderConversation(messages = messages)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("private_vault_conversation_list").performScrollToIndex(15)
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("private_vault_jump_to_latest_button")
            .assertIsDisplayed()
            .assertContentDescriptionEquals(context.getString(R.string.private_vault_jump_to_latest_cd))
        composeRule.onNodeWithTag("private_vault_jump_to_latest_badge").assertDoesNotExist()

        val incoming1 = sampleConversationMessage(id = 21L, isOutbound = false, body = "Vault inbound 21")
        messages = messages + incoming1
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("private_vault_jump_to_latest_button")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .assertContentDescriptionEquals(
                context.resources.getQuantityString(R.plurals.private_vault_jump_to_latest_unread_cd, 1, 1),
            )
        assertVaultJumpToLatestUnreadAnnouncement(context, expectedCount = 1)
        composeRule.onNodeWithTag("private_vault_jump_to_latest_badge").assertIsDisplayed()
        composeRule.onNodeWithText("1", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("1", useUnmergedTree = false).assertDoesNotExist()

        val incoming2 = sampleConversationMessage(id = 22L, isOutbound = false, body = "Vault inbound 22")
        val incoming3 = sampleConversationMessage(id = 23L, isOutbound = false, body = "Vault inbound 23")
        messages = messages + incoming2 + incoming3
        composeRule.mainClock.advanceTimeBy(JUMP_TO_LATEST_ANNOUNCEMENT_THROTTLE_MS)
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("private_vault_jump_to_latest_button")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .assertContentDescriptionEquals(
                context.resources.getQuantityString(R.plurals.private_vault_jump_to_latest_unread_cd, 3, 3),
            )
        assertVaultJumpToLatestUnreadAnnouncement(context, expectedCount = 3)
        composeRule.onNodeWithText("3", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("3", useUnmergedTree = false).assertDoesNotExist()

        composeRule.onNodeWithTag("private_vault_jump_to_latest_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_jump_to_latest_button").assertDoesNotExist()

        composeRule.onNodeWithTag("private_vault_conversation_list").performScrollToIndex(15)
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("private_vault_jump_to_latest_button")
            .assertIsDisplayed()
            .assertContentDescriptionEquals(context.getString(R.string.private_vault_jump_to_latest_cd))
        composeRule.onNodeWithTag("private_vault_jump_to_latest_badge").assertDoesNotExist()
    }

    private fun assertVaultJumpToLatestUnreadAnnouncement(
        context: android.content.Context,
        expectedCount: Int,
    ) {
        val expectedAnnouncement =
            context.resources.getQuantityString(
                DesignSystemR.plurals.jump_to_latest_unread_announcement,
                expectedCount,
                expectedCount,
            )
        composeRule
            .onNode(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite) and
                    hasContentDescription(expectedAnnouncement),
            ).assertExists()
            .assertHasNoClickAction()
    }

    @Test
    fun scrolledUpConversation_jumpToLatestBadgeCapsAt999PlusAndResetsOnClick() {
        val context = RuntimeEnvironment.getApplication()
        var messages by mutableStateOf(sampleConversationMessages(count = 20))

        composeRule.setContent {
            MySmsTheme {
                RenderConversation(messages = messages)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("private_vault_conversation_list").performScrollToIndex(15)
        composeRule.waitForIdle()

        var nextId = 21L
        repeat(20) {
            val batch =
                (0 until 50).map { offset ->
                    val id = nextId + offset
                    sampleConversationMessage(id = id, isOutbound = false, body = "Burst inbound $id")
                }
            nextId += 50L
            messages = messages + batch
            composeRule.waitForIdle()
        }

        composeRule
            .onNodeWithTag("private_vault_jump_to_latest_button")
            .assertIsDisplayed()
            .assertContentDescriptionEquals(
                context.resources.getQuantityString(R.plurals.private_vault_jump_to_latest_unread_cd, 1_000, 1_000),
            )
        composeRule.onNodeWithTag("private_vault_jump_to_latest_badge").assertIsDisplayed()
        composeRule.onNodeWithText("999+", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("999+", useUnmergedTree = false).assertDoesNotExist()

        composeRule.onNodeWithTag("private_vault_jump_to_latest_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_jump_to_latest_button").assertDoesNotExist()
    }

    @Test
    fun groupVaultMessagesByThread_resolvesReplyAddressForMixedAndOneToOneMmsAndNullsGroupMms() {
        val mixedSms = inboundAlice.copy(messageMetaId = 601L, threadId = 60L, timestampMillis = 1_750_000_010_000L)
        val mixedLaterMms =
            mmsBob.copy(
                messageMetaId = 602L,
                threadId = 60L,
                address = "+15551112222, +15553334444",
                timestampMillis = 1_750_000_020_000L,
                displayTitle = "Alice Vance",
            )
        val singleMmsOnly =
            mmsBob.copy(
                messageMetaId = 611L,
                threadId = 61L,
                address = "+15553334444",
                timestampMillis = 1_750_000_030_000L,
            )
        val commaGroupMms =
            mmsBob.copy(
                messageMetaId = 621L,
                threadId = 62L,
                address = "+15551112222, +15553334444",
                displayTitle = "Family Group",
                timestampMillis = 1_750_000_040_000L,
            )
        val literalGroupMms =
            mmsBob.copy(
                messageMetaId = 631L,
                threadId = 63L,
                address = "Group MMS",
                displayTitle = "Group MMS",
                timestampMillis = 1_750_000_050_000L,
            )
        val semicolonMultiMms =
            mmsBob.copy(
                messageMetaId = 641L,
                threadId = 64L,
                address = "+15551112222; +15553334444",
                displayTitle = "Semicolon Group",
                timestampMillis = 1_750_000_060_000L,
            )

        val summariesByThreadId =
            groupVaultMessagesByThread(
                listOf(mixedSms, mixedLaterMms, singleMmsOnly, commaGroupMms, literalGroupMms, semicolonMultiMms),
            ).associateBy { it.threadId }

        assertEquals("+15551112222", summariesByThreadId.getValue(60L).replyAddress)
        assertEquals("+15553334444", summariesByThreadId.getValue(61L).replyAddress)
        assertNull(summariesByThreadId.getValue(62L).replyAddress)
        assertNull(summariesByThreadId.getValue(63L).replyAddress)
        assertNull(summariesByThreadId.getValue(64L).replyAddress)
    }

    @Test
    fun groupMmsThread_disablesInlineComposerAndShowsSingleRecipientBanner() {
        val context = RuntimeEnvironment.getApplication()
        val groupMmsMessage =
            mmsBob.copy(
                messageMetaId = 701L,
                threadId = 70L,
                address = "+15551112222, +15553334444",
                displayTitle = "Weekend Crew",
                previewSummary = "Group photo attached",
            )
        val sims =
            listOf(
                ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Alpha", displayName = "SIM 1", isDefaultSms = true),
            )
        var sendInvocations = 0

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    vaultMessages = listOf(groupMmsMessage),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                    isDefaultSmsApp = true,
                    activeSims = sims,
                    defaultSmsSubId = 1,
                    onSendVaultReply = { _, _, _ ->
                        sendInvocations += 1
                        OutboundSmsResult.Sent(listOf(Uri.parse("privatevault://sms/799")), resolvedSubId = 1)
                    },
                )
            }
        }

        waitForTagDisplayed("vault_item_701")
        composeRule.onNodeWithTag("vault_item_701").performClick()
        waitForTagDisplayed("private_vault_conversation_screen")
        composeRule.onNodeWithTag("vault_composer_reply_unsupported_banner").assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.private_vault_composer_single_sms_recipient_required))
            .assertIsDisplayed()
        composeRule.onNodeWithTag("vault_composer_input").assertIsNotEnabled()
        composeRule.onNodeWithTag("vault_composer_send_btn").assertIsNotEnabled()
        composeRule.onNodeWithTag("vault_sim_chip_1").assertIsNotEnabled()
        assertEquals(0, sendInvocations)
    }

    @Test
    fun mixedSmsAndMmsThread_keepsInlineComposerEnabledWithSmsReplyAddress() {
        val mixedSms = inboundAlice.copy(messageMetaId = 801L, threadId = 80L, timestampMillis = 1_750_000_010_000L)
        val mixedLaterMms =
            mmsBob.copy(
                messageMetaId = 802L,
                threadId = 80L,
                address = "+15551112222, +15553334444",
                displayTitle = "Alice Vance",
                timestampMillis = 1_750_000_020_000L,
            )
        val capturedReplyAddresses = mutableListOf<String?>()

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    vaultMessages = listOf(mixedSms, mixedLaterMms),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                    isDefaultSmsApp = true,
                    onSendVaultReply = { thread, _, subId ->
                        capturedReplyAddresses += thread.replyAddress
                        OutboundSmsResult.Sent(listOf(Uri.parse("privatevault://sms/899")), resolvedSubId = subId)
                    },
                )
            }
        }

        waitForTagDisplayed("vault_item_802")
        composeRule.onNodeWithTag("vault_item_802").performClick()
        waitForTagDisplayed("private_vault_conversation_screen")

        composeRule.onNodeWithTag("vault_composer_reply_unsupported_banner").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_composer_input").assertIsEnabled().performTextInput("Follow-up SMS")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_composer_send_btn").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("+15551112222"), capturedReplyAddresses)
    }

    @Test
    fun threadSmsEnvelopesFlow_stopsCollectingBelowStartedAndResumesOnStarted() {
        val envelopesFlow = MutableSharedFlow<List<ArchivedSmsEnvelopeEntity>>(replay = 0, extraBufferCapacity = 1)
        val lifecycleOwner = TestLifecycleOwner()
        val inboundEnvelope = sampleSmsEnvelope(101L, "Initial inbound 101", Telephony.Sms.MESSAGE_TYPE_INBOX)

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                MySmsTheme {
                    PrivateVaultManagementScreen(
                        isUnlocked = true,
                        vaultMessages = listOf(inboundAlice, outboundAlice),
                        onNavigateBack = {},
                        onRequestBiometricUnlock = {},
                        onUnvaultMessageToInbox = {},
                        onMoveVaultMessageToTrash = {},
                        onObserveThreadSmsEnvelopes = { envelopesFlow },
                    )
                }
            }
        }

        waitForTagDisplayed("vault_item_102")
        composeRule.onNodeWithTag("vault_item_102").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { envelopesFlow.subscriptionCount.value == 1 }
        assertEquals(1, envelopesFlow.subscriptionCount.value)

        envelopesFlow.tryEmit(listOf(inboundEnvelope, sampleSmsEnvelope(102L, "Initial outbound 102", Telephony.Sms.MESSAGE_TYPE_SENT)))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Initial outbound 102").assertIsDisplayed()

        composeRule.runOnIdle {
            lifecycleOwner.moveTo(Lifecycle.Event.ON_PAUSE)
            lifecycleOwner.moveTo(Lifecycle.Event.ON_STOP)
        }
        composeRule.waitForIdle()
        assertEquals(Lifecycle.State.CREATED, lifecycleOwner.lifecycle.currentState)
        assertEquals(0, envelopesFlow.subscriptionCount.value)

        envelopesFlow.tryEmit(listOf(inboundEnvelope, sampleSmsEnvelope(102L, "Stopped emission 102", Telephony.Sms.MESSAGE_TYPE_SENT)))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Stopped emission 102").assertDoesNotExist()
        composeRule.onNodeWithText("Initial outbound 102").assertIsDisplayed()

        composeRule.runOnIdle { lifecycleOwner.moveTo(Lifecycle.Event.ON_START) }
        composeRule.waitForIdle()
        assertEquals(Lifecycle.State.STARTED, lifecycleOwner.lifecycle.currentState)
        assertEquals(1, envelopesFlow.subscriptionCount.value)

        envelopesFlow.tryEmit(listOf(inboundEnvelope, sampleSmsEnvelope(102L, "Resumed outbound 102", Telephony.Sms.MESSAGE_TYPE_SENT)))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Resumed outbound 102").assertIsDisplayed()
    }

    @Test
    fun typingInReplyComposer_causesZeroExtraRecompositionsOnVisibleMessageBubbles() {
        val bubbleCompositions = ConcurrentHashMap<Long, AtomicInteger>()
        onPrivateVaultConversationBubbleComposedForTest = { id ->
            bubbleCompositions.computeIfAbsent(id) { AtomicInteger(0) }.incrementAndGet()
        }
        val sentPayloads = mutableListOf<String>()

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    vaultMessages = listOf(inboundAlice, outboundAlice),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                    isDefaultSmsApp = true,
                    onSendVaultReply = { _, body, subId ->
                        sentPayloads += body
                        OutboundSmsResult.Sent(listOf(Uri.parse("privatevault://sms/999")), resolvedSubId = subId)
                    },
                )
            }
        }

        waitForTagDisplayed("vault_item_102")
        composeRule.onNodeWithTag("vault_item_102").performClick()
        waitForTagDisplayed("vault_thread_msg_101")
        waitForTagDisplayed("vault_thread_msg_102")
        composeRule.onNodeWithTag("vault_composer_send_btn").assertIsNotEnabled()

        val baseline101 = bubbleCompositions[101L]?.get() ?: 0
        val baseline102 = bubbleCompositions[102L]?.get() ?: 0
        assertTrue("Expected initial composition for visible bubbles", baseline101 > 0 && baseline102 > 0)

        for (chunk in listOf("Hello", " private", " vault!")) {
            composeRule.onNodeWithTag("vault_composer_input").performTextInput(chunk)
            composeRule.waitForIdle()
        }

        composeRule.onNodeWithTag("vault_composer_char_counter").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_composer_send_btn").assertIsEnabled()
        assertEquals("Bubble 101 must skip recomposition while typing", baseline101, bubbleCompositions[101L]?.get() ?: 0)
        assertEquals("Bubble 102 must skip recomposition while typing", baseline102, bubbleCompositions[102L]?.get() ?: 0)

        composeRule.onNodeWithTag("vault_composer_send_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("Hello private vault!"), sentPayloads)
        composeRule.onNodeWithTag("vault_composer_send_btn").assertIsNotEnabled()
    }

    @Test
    fun normalMediaPicking_stagesAttachmentsInvokesHandoffAndComputesMmsBudget() {
        val pickedUri = Uri.parse("content://media/external/images/media/41")
        val registryOwner = fakePickerRegistryOwner(pickedVisualMedia = { listOf(pickedUri) })
        val uriLoader =
            fakeAttachmentUriLoader(
                inspectBlock = { uri ->
                    DraftMmsAttachment(
                        uri = uri.toString(),
                        contentType = "image/jpeg",
                        displayName = "secret_photo.jpg",
                        sizeBytes = 42_000L,
                    )
                },
            )
        var handoffBegan = 0
        var handoffEnded = 0

        composeRule.setContent {
            RenderVaultManagementWithPicker(
                registryOwner = registryOwner,
                vaultMessages = listOf(inboundAlice),
                uriLoader = uriLoader,
                onBeginExternalPickerHandoff = { handoffBegan += 1 },
                onEndExternalPickerHandoff = { handoffEnded += 1 },
            )
        }

        waitForTagDisplayed("vault_item_101")
        composeRule.onNodeWithTag("vault_item_101").performClick()
        waitForTagDisplayed("vault_composer_attach_media_btn")

        composeRule.onNodeWithTag("vault_composer_attach_media_btn").performClick()
        waitForTagDisplayed("vault_composer_attachments_row")
        waitForTagDisplayed("vault_composer_mms_budget")

        assertEquals(1, handoffBegan)
        assertEquals(1, handoffEnded)
        composeRule.onNodeWithText("secret_photo.jpg").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_composer_mms_budget").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_composer_send_btn").assertIsEnabled()
    }

    @Test
    fun threadDisappearanceWhileAttachmentsAndErrorStaged_clearsComposerForNextThread() {
        val pickedUri = Uri.parse("content://media/external/images/media/42")
        val registryOwner = fakePickerRegistryOwner(pickedVisualMedia = { listOf(pickedUri) })
        val uriLoader =
            fakeAttachmentUriLoader(
                inspectBlock = { uri ->
                    DraftMmsAttachment(
                        uri = uri.toString(),
                        contentType = "image/jpeg",
                        displayName = "alice_private.jpg",
                        sizeBytes = 32_000L,
                    )
                },
                readBlock = { null },
            )
        var vaultMessages by mutableStateOf(listOf(inboundAlice, mmsBob))

        composeRule.setContent {
            RenderVaultManagementWithPicker(
                registryOwner = registryOwner,
                vaultMessages = vaultMessages,
                uriLoader = uriLoader,
            )
        }

        waitForTagDisplayed("vault_item_101")
        composeRule.onNodeWithTag("vault_item_101").performClick()
        waitForTagDisplayed("vault_composer_attach_media_btn")
        composeRule.onNodeWithTag("vault_composer_attach_media_btn").performClick()
        waitForTagDisplayed("vault_composer_attachments_row")
        composeRule.onNodeWithTag("vault_composer_send_btn").assertIsEnabled().performClick()
        waitForTagDisplayed("vault_composer_attachment_error_banner")

        vaultMessages = listOf(mmsBob)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("private_vault_conversation_screen").fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag("private_vault_conversation_screen").assertDoesNotExist()

        waitForTagDisplayed("vault_item_201")
        composeRule.onNodeWithTag("vault_item_201").performClick()
        waitForTagDisplayed("private_vault_conversation_screen")
        composeRule.onNodeWithTag("vault_composer_attachments_row").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_composer_attachment_error_banner").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_composer_mms_budget").assertDoesNotExist()
        composeRule.onNodeWithText("alice_private.jpg").assertDoesNotExist()
    }

    @Test
    fun switchingVaultThreads_clearsStagedAttachmentsAndDraftInNextThread() {
        val pickedUri = Uri.parse("content://media/external/images/media/43")
        val registryOwner = fakePickerRegistryOwner(pickedVisualMedia = { listOf(pickedUri) })
        val uriLoader =
            fakeAttachmentUriLoader(
                inspectBlock = { uri ->
                    DraftMmsAttachment(
                        uri = uri.toString(),
                        contentType = "image/jpeg",
                        displayName = "thread_a_photo.jpg",
                        sizeBytes = 28_000L,
                    )
                },
            )

        composeRule.setContent {
            RenderVaultManagementWithPicker(
                registryOwner = registryOwner,
                vaultMessages = listOf(inboundAlice, mmsBob),
                uriLoader = uriLoader,
            )
        }

        waitForTagDisplayed("vault_item_101")
        composeRule.onNodeWithTag("vault_item_101").performClick()
        waitForTagDisplayed("vault_composer_input")
        composeRule.onNodeWithTag("vault_composer_input").performTextInput("Alice only draft")
        composeRule.onNodeWithTag("vault_composer_attach_media_btn").performClick()
        waitForTagDisplayed("vault_composer_attachments_row")
        composeRule.onNodeWithText("thread_a_photo.jpg").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_back_button").performClick()
        waitForTagDisplayed("vault_item_201")
        composeRule.onNodeWithTag("vault_item_201").performClick()
        waitForTagDisplayed("private_vault_conversation_screen")
        composeRule.onNodeWithTag("vault_composer_attachments_row").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_composer_mms_budget").assertDoesNotExist()
        composeRule.onNodeWithText("thread_a_photo.jpg").assertDoesNotExist()
        composeRule.onNodeWithText("Alice only draft").assertDoesNotExist()
    }

    @Test
    fun vaultLockDuringInFlightAttachmentInspection_cancelsJobAndLeavesZeroStagedAttachments() {
        assertInFlightInspectionCancelledOnSecurityTransition(enterDecoyMode = false)
    }

    @Test
    fun decoyModeDuringInFlightAttachmentInspection_cancelsJobAndLeavesZeroStagedAttachments() {
        assertInFlightInspectionCancelledOnSecurityTransition(enterDecoyMode = true)
    }

    private fun assertInFlightInspectionCancelledOnSecurityTransition(enterDecoyMode: Boolean) {
        val pickedUri = Uri.parse("content://media/external/images/media/44")
        val registryOwner = fakePickerRegistryOwner(pickedVisualMedia = { listOf(pickedUri) })
        val inspectionStarted = CountDownLatch(1)
        val releaseInspection = CountDownLatch(1)
        val inspectionFinished = CountDownLatch(1)
        val uriLoader =
            fakeAttachmentUriLoader(
                inspectBlock = { uri ->
                    inspectionStarted.countDown()
                    releaseInspection.await(5, TimeUnit.SECONDS)
                    try {
                        DraftMmsAttachment(
                            uri = uri.toString(),
                            contentType = "image/jpeg",
                            displayName = "delayed_secret.jpg",
                            sizeBytes = 50_000L,
                        )
                    } finally {
                        inspectionFinished.countDown()
                    }
                },
            )
        var unlocked by mutableStateOf(true)
        var decoy by mutableStateOf(false)

        composeRule.setContent {
            RenderVaultManagementWithPicker(
                registryOwner = registryOwner,
                vaultMessages = listOf(inboundAlice),
                uriLoader = uriLoader,
                isUnlocked = unlocked,
                isDecoyMode = decoy,
            )
        }

        waitForTagDisplayed("vault_item_101")
        composeRule.onNodeWithTag("vault_item_101").performClick()
        waitForTagDisplayed("vault_composer_attach_media_btn")
        composeRule.onNodeWithTag("vault_composer_attach_media_btn").performClick()
        assertTrue("Expected attachment inspection to start", inspectionStarted.await(5, TimeUnit.SECONDS))

        if (enterDecoyMode) {
            decoy = true
        } else {
            unlocked = false
        }
        composeRule.waitForIdle()
        releaseInspection.countDown()
        assertTrue("Expected in-flight inspection call to finish", inspectionFinished.await(5, TimeUnit.SECONDS))
        composeRule.waitForIdle()

        unlocked = true
        decoy = false
        waitForTagDisplayed("vault_item_101")
        composeRule.onNodeWithTag("vault_item_101").performClick()
        waitForTagDisplayed("private_vault_conversation_screen")

        composeRule.onNodeWithTag("vault_composer_attachments_row").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_composer_mms_budget").assertDoesNotExist()
        composeRule.onNodeWithText("delayed_secret.jpg").assertDoesNotExist()
    }

    @Composable
    private fun RenderVaultManagementWithPicker(
        registryOwner: ActivityResultRegistryOwner,
        vaultMessages: List<MessageMetaRecord>,
        uriLoader: MmsAttachmentUriLoader,
        isUnlocked: Boolean = true,
        isDecoyMode: Boolean = false,
        onBeginExternalPickerHandoff: () -> Unit = {},
        onEndExternalPickerHandoff: () -> Unit = {},
    ) {
        CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = isUnlocked,
                    isDecoyMode = isDecoyMode,
                    vaultMessages = vaultMessages,
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                    isDefaultSmsApp = true,
                    attachmentUriLoader = uriLoader,
                    onBeginExternalPickerHandoff = onBeginExternalPickerHandoff,
                    onEndExternalPickerHandoff = onEndExternalPickerHandoff,
                    onSendVaultMmsReply = { _, _, _, subId ->
                        OutboundSmsResult.Sent(listOf(Uri.parse("privatevault://mms/1")), resolvedSubId = subId)
                    },
                )
            }
        }
    }

    private fun waitForTagDisplayed(tag: String) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(tag).assertIsDisplayed()
    }

    private fun fakePickerRegistryOwner(
        pickedVisualMedia: () -> List<Uri>,
        pickedDocument: () -> Uri? = { null },
    ): ActivityResultRegistryOwner =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry =
                object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int,
                        contract: ActivityResultContract<I, O>,
                        input: I,
                        options: ActivityOptionsCompat?,
                    ) {
                        when (contract) {
                            is ActivityResultContracts.PickMultipleVisualMedia -> {
                                @Suppress("UNCHECKED_CAST")
                                dispatchResult(requestCode, pickedVisualMedia() as O)
                            }
                            is ActivityResultContracts.OpenDocument -> {
                                @Suppress("UNCHECKED_CAST")
                                dispatchResult(requestCode, pickedDocument() as O)
                            }
                        }
                    }
                }
        }

    private fun fakeAttachmentUriLoader(
        inspectBlock: (Uri) -> DraftMmsAttachment?,
        readBlock: (Uri) -> MmsAttachmentInput? = { null },
    ): MmsAttachmentUriLoader =
        object : MmsAttachmentUriLoader {
            override fun inspectUri(uri: Uri): DraftMmsAttachment? = inspectBlock(uri)

            override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? = readBlock(uri)
        }

    private class TestLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this)

        init {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        override val lifecycle: Lifecycle
            get() = registry

        fun moveTo(event: Lifecycle.Event) {
            registry.handleLifecycleEvent(event)
        }
    }

    private fun sampleConversationMessages(count: Int): List<PrivateVaultConversationItem> =
        (1..count).map { idx ->
            sampleConversationMessage(
                id = idx.toLong(),
                isOutbound = idx % 2 == 0,
                body = "Vault conversation message #$idx with realistic content for layout measurement.",
            )
        }

    private fun sampleConversationMessage(
        id: Long,
        isOutbound: Boolean,
        body: String,
    ): PrivateVaultConversationItem =
        PrivateVaultConversationItem(
            meta =
                inboundAlice.copy(
                    messageMetaId = id,
                    timestampMillis = 1_750_000_000_000L + id * 60_000L,
                    previewSummary = body,
                    isOutbound = isOutbound,
                ),
            bodyText = body,
            isOutbound = isOutbound,
            sendStatus = if (isOutbound) VaultMessageSendStatus.SENT else VaultMessageSendStatus.INBOUND,
        )

    private fun sampleSmsEnvelope(
        id: Long,
        body: String,
        smsType: Int,
    ): ArchivedSmsEnvelopeEntity =
        ArchivedSmsEnvelopeEntity(
            messageMetaId = id,
            originalProviderId = 0L,
            originalThreadId = 10L,
            address = "+15551112222",
            body = body,
            dateMillis = 1_750_000_000_000L + id * 60_000L,
            dateSentMillis = 0L,
            smsType = smsType,
            read = true,
            seen = true,
            status = Telephony.Sms.STATUS_NONE,
            subject = null,
            serviceCenter = null,
            protocolId = null,
            replyPathPresent = false,
            locked = false,
            subId = 1,
            errorCode = if (smsType == Telephony.Sms.MESSAGE_TYPE_FAILED) 1 else 0,
            creator = null,
            person = null,
        )

    private fun sampleReaderContent(
        id: Long,
        body: String,
    ): VaultArchivedMessageContent =
        VaultArchivedMessageContent(
            meta = inboundAlice.copy(messageMetaId = id, timestampMillis = 1_750_000_000_000L + id * 60_000L),
            senderAddress = "+15551112222",
            timestampMillis = 1_750_000_000_000L + id * 60_000L,
            subject = null,
            bodyText = body,
            attachments = emptyList(),
        )

    @Composable
    private fun RenderConversation(
        messages: List<PrivateVaultConversationItem>,
        activeSims: List<ActiveSimSlot> = emptyList(),
        selectedSubId: Int = -1,
        onSelectSim: (Int) -> Unit = {},
        retryingMessageIds: Set<Long> = emptySet(),
        draftText: String = "",
        onDraftChange: (String) -> Unit = {},
        onSendReply: () -> Unit = {},
    ) {
        PrivateVaultConversationScreen(
            thread = sampleAliceThread,
            messages = messages,
            isLoading = false,
            draftText = draftText,
            onDraftChange = onDraftChange,
            isDefaultSmsApp = true,
            activeSims = activeSims,
            selectedSubId = selectedSubId,
            onSelectSim = onSelectSim,
            isSending = false,
            retryingMessageIds = retryingMessageIds,
            onSendReply = onSendReply,
            onRetryFailedMessage = {},
            onOpenMessageDetails = {},
            onNavigateBack = {},
        )
    }

    @Test
    @Suppress("LongMethod")
    fun groupVaultMessagesByThread_preservesThreadOrderingCanonicalKeysAndReplyAddressParity() {
        val aliceZeroThreadId =
            inboundAlice.copy(
                messageMetaId = 901L,
                threadId = 0L,
                address = " +1 (555) 111-2222 ",
                timestampMillis = 1_750_000_005_000L,
            )
        val aliceSms =
            inboundAlice.copy(
                messageMetaId = 902L,
                threadId = 90L,
                address = "+15551112222",
                timestampMillis = 1_750_000_010_000L,
            )
        val aliceLaterMms =
            mmsBob.copy(
                messageMetaId = 903L,
                threadId = 90L,
                address = "+15559998888",
                displayTitle = "Alice Vance",
                timestampMillis = 1_750_000_020_000L,
            )
        val mmsOnlyEarly =
            mmsBob.copy(
                messageMetaId = 911L,
                threadId = 91L,
                address = "+15553334444",
                timestampMillis = 1_750_000_015_000L,
            )
        val mmsOnlyLatest =
            mmsBob.copy(
                messageMetaId = 912L,
                threadId = 91L,
                address = " +15557778888 ",
                timestampMillis = 1_750_000_020_000L,
            )
        val addrFallback =
            inboundAlice.copy(
                messageMetaId = 921L,
                threadId = 0L,
                address = "  vm-hdfcbk-t  ",
                displayTitle = "HDFC Bank",
                timestampMillis = 1_750_000_030_000L,
            )
        val metaFallback =
            mmsBob.copy(
                messageMetaId = 931L,
                threadId = 0L,
                address = "   ",
                displayTitle = "Unknown",
                timestampMillis = 1_750_000_001_000L,
            )

        val grouped =
            groupVaultMessagesByThread(
                listOf(
                    aliceLaterMms,
                    metaFallback,
                    mmsOnlyLatest,
                    aliceZeroThreadId,
                    addrFallback,
                    mmsOnlyEarly,
                    aliceSms,
                ),
            )

        // Thread ordering: latest timestamp descending, tie-break by latest messageMetaId descending
        assertEquals(
            listOf("addr:VM-HDFCBK-T", "thread:91", "thread:90", "meta:931"),
            grouped.map { it.threadKey },
        )

        val aliceSummary = grouped.first { it.threadKey == "thread:90" }
        assertEquals(listOf(901L, 902L, 903L), aliceSummary.messageIds)
        assertEquals("+15551112222", aliceSummary.replyAddress)

        val mmsSummary = grouped.first { it.threadKey == "thread:91" }
        assertEquals(listOf(911L, 912L), mmsSummary.messageIds)
        assertEquals("+15557778888", mmsSummary.replyAddress)

        val addrSummary = grouped.first { it.threadKey == "addr:VM-HDFCBK-T" }
        assertEquals("VM-HDFCBK-T", addrSummary.normalizedAddress)
        assertEquals("vm-hdfcbk-t", addrSummary.replyAddress)

        val metaSummary = grouped.first { it.threadKey == "meta:931" }
        assertNull(metaSummary.replyAddress)
    }

    @Test
    @Suppress("LongMethod")
    fun privateVaultHome_runsSingleGroupingPassOnBlankSearchAndClearsImmediatelyOnLockAndDecoy() {
        val groupingCalls = AtomicInteger(0)
        onGroupVaultMessagesByThreadInvokedForTest = { groupingCalls.incrementAndGet() }

        val messages = listOf(inboundAlice, outboundAlice, mmsBob)
        var unlocked by mutableStateOf(true)
        var decoy by mutableStateOf(false)
        var filteredOverride by mutableStateOf<List<MessageMetaRecord>?>(null)

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = unlocked,
                    isDecoyMode = decoy,
                    vaultMessages = messages,
                    filteredVaultMessages = filteredOverride,
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("vault_item_102").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("vault_item_201").assertIsDisplayed()
        assertEquals(
            "Expected exactly one grouping pass on blank search",
            1,
            groupingCalls.get(),
        )

        // Passing the same list reference as filteredVaultMessages (pending search) reuses allGroupedThreads
        filteredOverride = messages
        composeRule.waitForIdle()
        assertEquals(
            "Reusing identical filteredVaultMessages reference must not trigger a second grouping pass",
            1,
            groupingCalls.get(),
        )

        // Locking clears grouped state immediately without triggering extra grouping passes
        unlocked = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_item_102").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_item_201").assertDoesNotExist()
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").assertIsDisplayed()
        assertEquals(1, groupingCalls.get())

        // Re-unlocking then entering decoy mode clears grouped state immediately
        unlocked = true
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("vault_item_102").fetchSemanticsNodes().isNotEmpty()
        }
        val callsBeforeDecoy = groupingCalls.get()
        decoy = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_item_102").assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_empty_state").assertIsDisplayed()
        assertEquals(callsBeforeDecoy, groupingCalls.get())
    }

    @Test
    @Suppress("LongMethod")
    fun activeThread_staysStableDuringInFlightGroupingAndClosesOnlyWhenRemovedAfterCompletion() {
        var vaultMessages by mutableStateOf(listOf(inboundAlice, outboundAlice, mmsBob))

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    vaultMessages = vaultMessages,
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("vault_item_102").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("vault_item_102").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_conversation_screen").assertIsDisplayed()

        // Pause the next offloaded grouping pass while vaultMessages updates
        val groupingStarted = CountDownLatch(1)
        val allowGroupingToFinish = CountDownLatch(1)
        onGroupVaultMessagesByThreadInvokedForTest = { incoming ->
            if (incoming.size == 4) {
                groupingStarted.countDown()
                allowGroupingToFinish.await(5, TimeUnit.SECONDS)
            }
        }

        val arrivalAlice =
            inboundAlice.copy(
                messageMetaId = 103L,
                timestampMillis = 1_750_000_120_000L,
                previewSummary = "Arrived while grouping",
            )
        vaultMessages = vaultMessages + arrivalAlice
        composeRule.waitForIdle()
        assertTrue(
            "Expected background grouping pass to start",
            groupingStarted.await(5, TimeUnit.SECONDS),
        )
        composeRule.waitForIdle()

        // Conversation must remain open while the grouping pass is still in-flight
        composeRule.onNodeWithTag("private_vault_conversation_screen").assertIsDisplayed()

        allowGroupingToFinish.countDown()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("vault_thread_msg_103").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("private_vault_conversation_screen").assertIsDisplayed()

        // Once the active thread is genuinely removed and grouping completes, conversation closes
        onGroupVaultMessagesByThreadInvokedForTest = null
        vaultMessages = listOf(mmsBob)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("private_vault_conversation_screen").fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag("vault_item_201").assertIsDisplayed()
    }

    @Test
    @Suppress("LongMethod")
    fun threadSearch_rendersDistinctActiveAndPassiveInlineHighlightsInBodyAndSubject() {
        val messages =
            listOf(
                sampleConversationMessage(
                    id = 901L,
                    isOutbound = false,
                    body = "Check subject details and subject code",
                ).copy(subject = "Subject dossier"),
                sampleConversationMessage(
                    id = 902L,
                    isOutbound = true,
                    body = "Latest subject confirmation",
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread =
                        PrivateVaultThreadSummary(
                            threadKey = "thread:90",
                            threadId = 90L,
                            address = "+15551112222",
                            normalizedAddress = "+15551112222",
                            displayTitle = "Alice Vance",
                        ),
                    messages = messages,
                    isLoading = false,
                    onDraftChange = {},
                    isDefaultSmsApp = true,
                    activeSims = emptyList(),
                    selectedSubId = -1,
                    onSelectSim = {},
                    isSending = false,
                    retryingMessageIds = emptySet(),
                    onSendReply = {},
                    onRetryFailedMessage = {},
                    onOpenMessageDetails = {},
                    onNavigateBack = {},
                    searchDebounceMs = 0L,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_thread_search_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_thread_search_input").performTextInput("subject")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("vault_thread_search_counter").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("vault_thread_search_counter").assertIsDisplayed()

        // Active match is message 902 (newest), passive match is message 901.
        val activeBodyText = annotatedTextInBubble("vault_thread_msg_902", "Latest subject confirmation")
        assertEquals(1, activeBodyText.spanStyles.size)
        assertEquals(7 to 14, activeBodyText.spanStyles[0].start to activeBodyText.spanStyles[0].end)

        val passiveBodyText = annotatedTextInBubble("vault_thread_msg_901", "Check subject details and subject code")
        assertEquals(2, passiveBodyText.spanStyles.size)
        assertEquals(6 to 13, passiveBodyText.spanStyles[0].start to passiveBodyText.spanStyles[0].end)
        assertEquals(26 to 33, passiveBodyText.spanStyles[1].start to passiveBodyText.spanStyles[1].end)

        // Subject highlight must skip the localized "Subject: " prefix and highlight only "Subject" in "Subject dossier".
        val passiveSubjectText = annotatedTextInBubble("vault_thread_msg_901", "Subject: Subject dossier")
        assertEquals(1, passiveSubjectText.spanStyles.size)
        assertEquals(9 to 16, passiveSubjectText.spanStyles[0].start to passiveSubjectText.spanStyles[0].end)

        // Active and passive highlight background colors must be visually distinct.
        assertTrue(
            "Active and passive inline highlight styles must differ",
            activeBodyText.spanStyles[0].item.background != passiveBodyText.spanStyles[0].item.background,
        )
    }

    @Test
    @Suppress("LongMethod")
    fun threadSearch_refiningActiveQueryDuringDebounce_hidesStaleCounterShowsLoadingAndDisablesNav() {
        val messages =
            listOf(
                sampleConversationMessage(id = 911L, isOutbound = false, body = "Secret alpha"),
                sampleConversationMessage(id = 912L, isOutbound = true, body = "Secret beta"),
            )

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread =
                        PrivateVaultThreadSummary(
                            threadKey = "thread:91",
                            threadId = 91L,
                            address = "+15551112222",
                            normalizedAddress = "+15551112222",
                            displayTitle = "Alice Vance",
                        ),
                    messages = messages,
                    isLoading = false,
                    onDraftChange = {},
                    isDefaultSmsApp = true,
                    activeSims = emptyList(),
                    selectedSubId = -1,
                    onSelectSim = {},
                    isSending = false,
                    retryingMessageIds = emptySet(),
                    onSendReply = {},
                    onRetryFailedMessage = {},
                    onOpenMessageDetails = {},
                    onNavigateBack = {},
                    searchDebounceMs = VAULT_SEARCH_DEBOUNCE_MS,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_thread_search_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_thread_search_input").performTextInput("secret")
        composeRule.mainClock.advanceTimeBy(VAULT_SEARCH_DEBOUNCE_MS + 50L)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("vault_thread_search_counter").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("vault_thread_search_prev").assertIsEnabled()
        composeRule.onNodeWithTag("vault_thread_search_next").assertIsEnabled()

        // Refine the already-matching query while debounce is pending.
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onNodeWithTag("vault_thread_search_input").performTextInput(" beta")
            composeRule.mainClock.advanceTimeBy(50L)

            composeRule.onNodeWithTag("vault_thread_search_counter").assertDoesNotExist()
            composeRule.onNodeWithContentDescription("Searching").assertIsDisplayed()
            composeRule.onNodeWithTag("vault_thread_search_prev").assertIsNotEnabled()
            composeRule.onNodeWithTag("vault_thread_search_next").assertIsNotEnabled()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }

        composeRule.mainClock.advanceTimeBy(VAULT_SEARCH_DEBOUNCE_MS + 50L)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("vault_thread_search_counter").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription("Searching").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_thread_search_prev").assertIsEnabled()
        composeRule.onNodeWithTag("vault_thread_search_next").assertIsEnabled()
    }

    @Test
    @Suppress("LongMethod")
    fun threadSearch_anchorsFocusByMessageIdAcrossInsertionsAndDeletions() {
        var messages by mutableStateOf(
            listOf(
                sampleConversationMessage(id = 921L, isOutbound = false, body = "First secret"),
                sampleConversationMessage(id = 922L, isOutbound = false, body = "Second secret"),
                sampleConversationMessage(id = 923L, isOutbound = true, body = "Third secret"),
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread =
                        PrivateVaultThreadSummary(
                            threadKey = "thread:92",
                            threadId = 92L,
                            address = "+15551112222",
                            normalizedAddress = "+15551112222",
                            displayTitle = "Alice Vance",
                        ),
                    messages = messages,
                    isLoading = false,
                    onDraftChange = {},
                    isDefaultSmsApp = true,
                    activeSims = emptyList(),
                    selectedSubId = -1,
                    onSelectSim = {},
                    isSending = false,
                    retryingMessageIds = emptySet(),
                    onSendReply = {},
                    onRetryFailedMessage = {},
                    onOpenMessageDetails = {},
                    onNavigateBack = {},
                    searchDebounceMs = 0L,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_thread_search_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_thread_search_input").performTextInput("secret")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("vault_thread_search_counter").fetchSemanticsNodes().isNotEmpty()
        }
        // Step back once from 923 (3/3) to 922 (2/3).
        composeRule.onNodeWithTag("vault_thread_search_prev").performClick()
        composeRule.waitForIdle()
        assertActiveSearchBubble("vault_thread_msg_922")

        // Insert an earlier matching message -> focus stays anchored on 922 and counter becomes 3 / 4.
        messages =
            listOf(sampleConversationMessage(id = 920L, isOutbound = false, body = "Earlier secret")) + messages
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("vault_thread_search_counter").assert(hasText("3 / 4"))
                true
            }.getOrDefault(false)
        }
        assertActiveSearchBubble("vault_thread_msg_922")

        // Remove an earlier matching message -> focus stays anchored on 922 and counter becomes 2 / 3.
        messages = messages.filterNot { it.meta.messageMetaId == 920L }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("vault_thread_search_counter").assert(hasText("2 / 3"))
                true
            }.getOrDefault(false)
        }
        assertActiveSearchBubble("vault_thread_msg_922")

        // Remove the focused message 922 itself -> falls back cleanly to newest remaining match (923, 2 / 2).
        messages = messages.filterNot { it.meta.messageMetaId == 922L }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("vault_thread_search_counter").assert(hasText("2 / 2"))
                true
            }.getOrDefault(false)
        }
        assertActiveSearchBubble("vault_thread_msg_923")
    }

    @Test
    fun threadRow_formatsTimestampUsingLocalLocaleAndRecomposesOnLocaleChange() {
        val context = RuntimeEnvironment.getApplication()
        val timestampMillis = Instant.parse("2026-05-15T14:30:00Z").toEpochMilli()
        val expectedFr = formatVaultReaderTimestamp(context = context, timestampMillis = timestampMillis, locale = Locale.FRANCE)
        val expectedUs = formatVaultReaderTimestamp(context = context, timestampMillis = timestampMillis, locale = Locale.US)
        assertNotEquals(expectedFr, expectedUs)

        val message = inboundAlice.copy(timestampMillis = timestampMillis)
        var localeTag by mutableStateOf("fr-FR")

        composeRule.setContent {
            CompositionLocalProvider(LocalProvidableLocaleList provides ComposeLocaleList(localeTag)) {
                MySmsTheme {
                    PrivateVaultManagementScreen(
                        isUnlocked = true,
                        vaultMessages = listOf(message),
                        onNavigateBack = {},
                        onRequestBiometricUnlock = {},
                        onUnvaultMessageToInbox = {},
                        onMoveVaultMessageToTrash = {},
                        onUnvaultMessagesToInbox = {},
                    )
                }
            }
        }
        waitForTagDisplayed("vault_item_101")

        composeRule.onNodeWithText(expectedFr, substring = true, useUnmergedTree = true).assertIsDisplayed()

        composeRule.runOnIdle { localeTag = "en-US" }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(expectedUs, substring = true, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText(expectedFr, substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    private fun annotatedTextInBubble(
        bubbleTag: String,
        expectedText: String,
    ): AnnotatedString {
        val node =
            composeRule
                .onNode(
                    hasAnyAncestor(hasTestTag(bubbleTag)) and
                        SemanticsMatcher("contains text '$expectedText'") { semanticsNode ->
                            semanticsNode.config
                                .getOrNull(SemanticsProperties.Text)
                                ?.any { it.text == expectedText } == true
                        },
                    useUnmergedTree = true,
                ).fetchSemanticsNode()
        return node.config
            .getOrNull(SemanticsProperties.Text)
            ?.first { it.text == expectedText }
            ?: error("Expected AnnotatedString '$expectedText' inside $bubbleTag")
    }

    private fun assertActiveSearchBubble(bubbleTag: String) {
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag(bubbleTag)) and
                    SemanticsMatcher("active match state") { node ->
                        node.config.getOrNull(SemanticsProperties.StateDescription) == "Current search match"
                    },
            ).assertIsDisplayed()
    }

    private fun SemanticsNodeInteraction.textColor(): Color {
        val results = mutableListOf<TextLayoutResult>()
        val action = fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult]
        val succeeded = action.action?.invoke(results) == true
        assertTrue("Expected GetTextLayoutResult to succeed", succeeded && results.isNotEmpty())
        return results
            .first()
            .layoutInput.style.color
    }

    private fun SemanticsNodeInteraction.contentDescriptionText(): String =
        fetchSemanticsNode()
            .config[SemanticsProperties.ContentDescription]
            .joinToString(separator = " ")
}
