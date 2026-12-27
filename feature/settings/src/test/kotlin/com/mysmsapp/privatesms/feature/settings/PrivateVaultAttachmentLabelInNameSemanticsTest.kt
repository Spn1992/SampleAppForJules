package com.mysmsapp.privatesms.feature.settings

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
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
class PrivateVaultAttachmentLabelInNameSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun clickableVaultAttachmentSurface_preservesMergedVisibleTextAndOnClickLabel() {
        val mmsItem = sampleVaultMmsItem()
        val content = sampleVaultContent(mmsItem)

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultMessageReaderSheet(
                    item = mmsItem,
                    content = content,
                    isLoading = false,
                    onDismiss = {},
                    onUnvault = {},
                    onMoveToTrash = {},
                    onOpenPhotoPreview = { _, _ -> },
                )
            }
        }

        val attachmentNode =
            composeRule
                .onNodeWithTag("vault_reader_attachment_0")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .fetchSemanticsNode()

        assertNull(attachmentNode.config.getOrNull(SemanticsProperties.ContentDescription))
        val mergedText =
            attachmentNode.config
                .getOrNull(SemanticsProperties.Text)
                ?.joinToString(separator = " ") { it.text }
                .orEmpty()
        assertTrue("Expected summary text in '$mergedText'", mergedText.contains("receipt.png"))
        assertTrue("Expected tap hint in '$mergedText'", mergedText.contains("Tap to view in vault"))
        assertEquals(
            "View encrypted photo receipt.png in vault",
            attachmentNode.config.getOrNull(SemanticsActions.OnClick)?.label,
        )
        composeRule
            .onAllNodes(isRoot())
            .fetchSemanticsNodes()
            .forEach { it.assertSubtreeVoiceLabelAndToggleSemantics() }
    }

    private fun sampleVaultMmsItem(): MessageMetaRecord =
        MessageMetaRecord(
            messageMetaId = 901L,
            threadId = 77L,
            address = "+15550009999",
            protocol = MessageProtocol.MMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = 1_760_000_000_000L,
            isRead = true,
            displayTitle = "Private Contact",
            previewSummary = "Encrypted receipt photo",
            attachmentCount = 1,
            mmsPhotoCount = 1,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
        )

    private fun sampleVaultContent(mmsItem: MessageMetaRecord): VaultArchivedMessageContent =
        VaultArchivedMessageContent(
            meta = mmsItem,
            senderAddress = mmsItem.address,
            timestampMillis = mmsItem.timestampMillis,
            subject = "Receipt",
            bodyText = "See attached photo",
            attachments =
                listOf(
                    VaultAttachmentMetadata(
                        displayName = "receipt.png",
                        mimeType = "image/png",
                        byteSize = 4096L,
                        encryptedAttachment =
                            EncryptedAttachmentMetadata(
                                relativeFilePath = "vault_attachments/receipt.tink",
                                plaintextSha256 = "abc123",
                                ciphertextSha256 = "def456",
                                plaintextByteSize = 4096L,
                                associatedData = "vault:msg:901:part:1",
                            ),
                    ),
                ),
        )
}
