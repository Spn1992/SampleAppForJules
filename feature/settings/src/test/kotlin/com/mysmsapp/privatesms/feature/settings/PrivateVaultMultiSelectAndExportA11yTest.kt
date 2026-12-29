package com.mysmsapp.privatesms.feature.settings

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.assertNoNestedInteractiveNodes
import com.mysmsapp.privatesms.core.designsystem.component.assertSelectableGroupChildrenAreSelectable
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureDetails
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class PrivateVaultMultiSelectAndExportA11yTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun multiSelectBubbles_exposeUnifiedCheckboxSemantics_attachMessageText_andAvoidNestedInteractiveNodes() {
        val attachmentMeta =
            EncryptedAttachmentMetadata(
                relativeFilePath = "vault/doc.tink",
                plaintextSha256 = "plain-sha",
                ciphertextSha256 = "cipher-sha",
                plaintextByteSize = 2048L,
                associatedData = "vault:msg:901:part:0",
            )
        val messageWithAttachment =
            testMessage(
                id = 901L,
                timestampMillis = 1_750_000_000_000L,
                body = "Quarterly private ledger",
            ).copy(
                subject = "Confidential",
                attachments =
                    listOf(
                        VaultAttachmentMetadata(
                            displayName = "ledger.pdf",
                            mimeType = "application/pdf",
                            byteSize = 2048L,
                            encryptedAttachment = attachmentMeta,
                        ),
                    ),
            )
        val failedOutbound =
            testMessage(
                id = 902L,
                timestampMillis = 1_750_000_060_000L,
                body = "Retryable secret reply",
                isOutbound = true,
            ).copy(
                sendStatus = VaultMessageSendStatus.FAILED,
                failureDetails = SmsSendFailureDetails(reason = SmsSendFailureReason.NO_SERVICE, resultCode = 4),
            )

        renderConversation(listOf(messageWithAttachment, failedOutbound))
        composeRule.onNodeWithTag("vault_thread_msg_bubble_901").performTouchInput { longClick() }
        composeRule.waitForIdle()

        val bubble901 = composeRule.onNodeWithTag("vault_thread_msg_bubble_901").fetchSemanticsNode()
        val bubble902 = composeRule.onNodeWithTag("vault_thread_msg_bubble_902").fetchSemanticsNode()

        assertCheckboxBubbleSemantics(bubble901, expectedState = ToggleableState.On, expectedBody = "Quarterly private ledger")
        assertCheckboxBubbleSemantics(bubble902, expectedState = ToggleableState.Off, expectedBody = "Retryable secret reply")
        assertTrue(
            "Expected subject to merge into checkbox bubble text",
            bubble901.mergedText().contains("Confidential"),
        )
        assertTrue(
            "Expected attachment summary to merge into checkbox bubble text",
            bubble901.mergedText().contains("ledger.pdf"),
        )

        bubble901.assertNoNestedInteractiveNodes()
        bubble902.assertNoNestedInteractiveNodes()
        bubble901.assertSubtreeVoiceLabelAndToggleSemantics()
        bubble902.assertSubtreeVoiceLabelAndToggleSemantics()
    }

    @Test
    fun multiSelect_placesPoliteLiveRegionOnCountLabel_andSuppressesLiveRegionsInsideBubbles() {
        val failedOutbound =
            testMessage(
                id = 911L,
                timestampMillis = 1_750_000_000_000L,
                body = "Outbound failure note",
                isOutbound = true,
            ).copy(
                sendStatus = VaultMessageSendStatus.FAILED,
                failureDetails = SmsSendFailureDetails(reason = SmsSendFailureReason.NO_SERVICE, resultCode = 4),
            )
        val inbound = testMessage(id = 912L, timestampMillis = 1_750_000_060_000L, body = "Inbound note")

        renderConversation(listOf(failedOutbound, inbound))
        composeRule.onNodeWithTag("vault_thread_msg_bubble_911").performTouchInput { longClick() }
        composeRule.waitForIdle()

        val countNode = composeRule.onNodeWithTag("vault_multiselect_count_label")
        countNode
            .assertIsDisplayed()
            .assertTextContains("1 selected")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        assertFalse(
            "Live region count label must not be interactive",
            SemanticsActions.OnClick in countNode.fetchSemanticsNode().config,
        )

        val bubble911 = composeRule.onNodeWithTag("vault_thread_msg_bubble_911").fetchSemanticsNode()
        assertFalse(
            "Failed bubble must not expose liveRegion during multi-select",
            bubble911.hasLiveRegionInSubtree(),
        )

        composeRule.onNodeWithTag("vault_thread_msg_bubble_912").performClick()
        composeRule.waitForIdle()
        countNode
            .assertTextContains("2 selected")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun multiSelectTopBar_at200PercentFontScale_doesNotTruncateOrClipSelectedCount() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(360.dp)) {
                        PrivateVaultConversationMultiSelectTopBar(
                            selectedCount = 123,
                            totalCount = 240,
                            callbacks =
                                VaultConversationMultiSelectCallbacks(
                                    onClose = {},
                                    onToggleSelectAll = {},
                                    onCopySelected = {},
                                    onExportSelected = {},
                                    onUnvaultSelected = {},
                                    onMoveSelectedToTrash = {},
                                ),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val countNode = composeRule.onNodeWithTag("vault_multiselect_count_label")
        countNode.assertIsDisplayed().assertTextContains("123 selected")

        val layoutResults = mutableListOf<TextLayoutResult>()
        val succeeded =
            countNode
                .fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult]
                .action
                ?.invoke(layoutResults) == true
        assertTrue("Expected GetTextLayoutResult to succeed", succeeded && layoutResults.isNotEmpty())
        val layout = layoutResults.first()
        assertFalse("Selected count must not overflow vertically at 200% font scale", layout.didOverflowHeight)
        for (line in 0 until layout.lineCount) {
            assertFalse("Line $line must not ellipsize at 200% font scale", layout.isLineEllipsized(line))
            assertTrue(
                "Line $line right (${layout.getLineRight(line)}) must fit within width (${layout.size.width})",
                layout.getLineRight(line) <= layout.size.width + 1f,
            )
        }

        for (tag in listOf(
            "vault_multiselect_close_btn",
            "vault_multiselect_select_all_btn",
            "vault_multiselect_copy_btn",
            "vault_multiselect_export_btn",
            "vault_multiselect_unvault_btn",
            "vault_multiselect_trash_btn",
        )) {
            composeRule
                .onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    fun exportConfirmDialog_exposesHeadingSemanticsOnFormatSection_andValidRadioGroup() {
        composeRule.setContent {
            MySmsTheme {
                PrivateVaultExportConfirmDialog(
                    selectedCount = 3,
                    onConfirm = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("vault_export_format_heading")
            .assertIsDisplayed()
            .assertTextContains("Export format")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        val dialogRoots = composeRule.onAllNodes(isRoot()).fetchSemanticsNodes()
        assertTrue("Expected dialog root semantics node", dialogRoots.isNotEmpty())
        dialogRoots.forEach { root ->
            root.assertNoNestedInteractiveNodes()
            root.assertSelectableGroupChildrenAreSelectable()
            root.assertSubtreeVoiceLabelAndToggleSemantics()
        }
    }

    private fun renderConversation(messages: List<PrivateVaultConversationItem>) {
        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread =
                        PrivateVaultThreadSummary(
                            threadKey = "thread:99",
                            threadId = 99L,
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
                    onUserInteraction = {},
                    onMoveSelectedMessagesToTrash = {},
                    onUnvaultSelectedMessages = {},
                    onExportSelectedMessages = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertCheckboxBubbleSemantics(
        node: SemanticsNode,
        expectedState: ToggleableState,
        expectedBody: String,
    ) {
        assertEquals(Role.Checkbox, node.config.getOrNull(SemanticsProperties.Role))
        assertEquals(expectedState, node.config.getOrNull(SemanticsProperties.ToggleableState))
        assertNull("Checkbox bubble must not also set Selected", node.config.getOrNull(SemanticsProperties.Selected))
        assertTrue(
            "Expected message body '$expectedBody' to be attached to checkbox bubble text '${node.mergedText()}'",
            node.mergedText().contains(expectedBody),
        )
    }

    private fun SemanticsNode.mergedText(): String =
        config
            .getOrNull(SemanticsProperties.Text)
            ?.joinToString(separator = " ") { it.text }
            .orEmpty()

    private fun SemanticsNode.hasLiveRegionInSubtree(): Boolean =
        SemanticsProperties.LiveRegion in config || children.any { it.hasLiveRegionInSubtree() }

    private fun testMessage(
        id: Long,
        timestampMillis: Long,
        body: String,
        isOutbound: Boolean = false,
    ): PrivateVaultConversationItem =
        PrivateVaultConversationItem(
            meta =
                MessageMetaRecord(
                    messageMetaId = id,
                    threadId = 99L,
                    address = "+15551112222",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = null,
                    storageState = MessageStorageState.VAULT_OWNED,
                    originBeforeTrash = null,
                    timestampMillis = timestampMillis,
                    isRead = true,
                    displayTitle = "Alice Vance",
                    previewSummary = body,
                    attachmentCount = 0,
                    mmsPhotoCount = 0,
                    trashedAtMillis = null,
                    purgeEligibleAtMillis = null,
                    isOutbound = isOutbound,
                ),
            bodyText = body,
            subject = null,
            isOutbound = isOutbound,
            timestampMillis = timestampMillis,
        )
}
