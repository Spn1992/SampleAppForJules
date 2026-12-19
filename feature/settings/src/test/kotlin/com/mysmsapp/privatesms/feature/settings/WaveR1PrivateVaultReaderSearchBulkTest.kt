package com.mysmsapp.privatesms.feature.settings

import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveR1PrivateVaultReaderSearchBulkTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val smsVaultItem =
        MessageMetaRecord(
            messageMetaId = 201L,
            threadId = 10L,
            address = "+15551112222",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = 1_730_000_000_000L,
            isRead = true,
            displayTitle = "Dr. Patel",
            previewSummary = "Lab results ready...",
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
        )

    private val mmsVaultItem =
        MessageMetaRecord(
            messageMetaId = 202L,
            threadId = 11L,
            address = "+15553334444",
            protocol = MessageProtocol.MMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = 1_730_000_050_000L,
            isRead = true,
            displayTitle = "Legal Counsel",
            previewSummary = "Contract draft",
            attachmentCount = 1,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
        )

    @Test
    fun filterPrivateVaultMessages_matchesArchivedBodyText() {
        val archivedBodies = mapOf(201L to "Full blood panel cholesterol normal 180")
        val matches =
            filterPrivateVaultMessages(
                messages = listOf(smsVaultItem, mmsVaultItem),
                query = "cholesterol 180",
                archivedSearchableTextById = archivedBodies,
            )
        assertEquals(listOf(smsVaultItem), matches)
    }

    @Test
    fun privateVaultManagementScreen_inPlaceReaderSearchBulkAndLockClearing() {
        var unlocked by mutableStateOf(true)
        var interactionCount = 0
        val unvaultedBatches = mutableListOf<List<Long>>()
        val trashedBatches = mutableListOf<List<Long>>()

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = unlocked,
                    vaultMessages = listOf(smsVaultItem, mmsVaultItem),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = { unvaultedBatches.add(listOf(it)) },
                    onMoveVaultMessageToTrash = { trashedBatches.add(listOf(it)) },
                    onUnvaultMessagesToInbox = { unvaultedBatches.add(it) },
                    onMoveVaultMessagesToTrash = { trashedBatches.add(it) },
                    archivedSearchableTextById = mapOf(201L to "secret hemoglobin value 14.2"),
                    onLoadReaderContent = { item -> buildFakeVaultReaderContent(item) },
                    onUserInteraction = { interactionCount++ },
                )
            }
        }

        // 1. Search matches archived body text
        composeRule.onNodeWithTag("private_vault_search_input").performTextInput("hemoglobin")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_item_201").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_item_202").assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_search_clear_btn").performClick()
        composeRule.waitForIdle()

        // 2. Tap card opens in-place reader sheet with full decrypted body and attachment metadata
        composeRule.onNodeWithTag("vault_item_202").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_reader_sheet").assertIsDisplayed()
        composeRule.onNodeWithText("Confidential NDA", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Full decrypted body for Legal Counsel", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("nda_final.pdf", substring = true).assertIsDisplayed()

        // 3. Direct Move to Trash from reader sheet invokes callback and closes sheet
        composeRule.onNodeWithTag("vault_reader_trash_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf(202L)), trashedBatches)
        composeRule.onNodeWithTag("private_vault_reader_sheet").assertDoesNotExist()

        // 4. Multi-select via Select button -> Select All -> bulk Unvault in single batch call
        composeRule.onNodeWithTag("private_vault_select_btn").performClick()
        composeRule.onNodeWithTag("private_vault_select_all_btn").performClick()
        composeRule.onNodeWithTag("private_vault_bulk_unvault_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf(201L, 202L)), unvaultedBatches)

        // 5. Re-open reader and lock -> reader immediately dismisses and lock gate is shown
        composeRule.onNodeWithTag("vault_item_201").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_reader_sheet").assertIsDisplayed()

        unlocked = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_reader_sheet").assertDoesNotExist()
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").assertIsDisplayed()
        assertTrue(interactionCount > 0)
    }

    private fun buildFakeVaultReaderContent(item: MessageMetaRecord): VaultArchivedMessageContent =
        VaultArchivedMessageContent(
            meta = item,
            senderAddress = item.address,
            timestampMillis = item.timestampMillis,
            subject = if (item.protocol == MessageProtocol.MMS) "Confidential NDA" else null,
            bodyText = "Full decrypted body for ${item.displayTitle}",
            attachments =
                if (item.protocol == MessageProtocol.MMS) {
                    listOf(
                        VaultAttachmentMetadata(
                            displayName = "nda_final.pdf",
                            mimeType = "application/pdf",
                            byteSize = 2048L,
                        ),
                    )
                } else {
                    emptyList()
                },
        )
}
