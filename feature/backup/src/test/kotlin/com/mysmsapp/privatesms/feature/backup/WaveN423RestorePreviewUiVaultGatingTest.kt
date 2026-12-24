package com.mysmsapp.privatesms.feature.backup

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationSummary
import com.mysmsapp.privatesms.feature.backup.ui.PendingRestorePreview
import com.mysmsapp.privatesms.feature.backup.ui.RestoreArchiveSource
import com.mysmsapp.privatesms.feature.backup.ui.RestorePreviewBottomSheet
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN423RestorePreviewUiVaultGatingTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun restorePreviewSheet_lockedMode_hidesProtectedConversationsAndShowsNotice() {
        val pending = buildPreviewWithProtectedConversation()

        composeRule.setContent {
            MySmsTheme {
                RestorePreviewBottomSheet(
                    pending = pending,
                    isRestoring = false,
                    onSelectionChange = {},
                    onConflictPolicyChange = {},
                    onConfirmRestore = {},
                    onDismiss = {},
                    isVaultUnlocked = false,
                    showProtectedVaultNotice = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("1 in backup").assertIsDisplayed()
        composeRule
            .onNodeWithTag("restore_preview_protected_vault_notice")
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithTag("restore_preview_conversations_btn").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Public Contact").assertIsDisplayed()
        composeRule.onAllNodesWithText("VaultMarkerContact", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("VAULT_SECRET_MARKER_123", substring = true).assertCountEquals(0)

        composeRule.onNodeWithTag("restore_conversation_search_input").performTextInput("VAULT_SECRET")
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("VaultMarkerContact", substring = true).assertCountEquals(0)
    }

    @Test
    fun restorePreviewSheet_decoyOrStealthMode_suppressesProtectedNoticeAndHidesProtectedConversations() {
        val pending = buildPreviewWithProtectedConversation()

        composeRule.setContent {
            MySmsTheme {
                RestorePreviewBottomSheet(
                    pending = pending,
                    isRestoring = false,
                    onSelectionChange = {},
                    onConflictPolicyChange = {},
                    onConfirmRestore = {},
                    onDismiss = {},
                    isVaultUnlocked = false,
                    showProtectedVaultNotice = false,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("1 in backup").assertIsDisplayed()
        composeRule.onAllNodesWithTag("restore_preview_protected_vault_notice").assertCountEquals(0)

        composeRule.onNodeWithTag("restore_preview_conversations_btn").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Public Contact").assertIsDisplayed()
        composeRule.onAllNodesWithText("VaultMarkerContact", substring = true).assertCountEquals(0)
    }

    @Test
    fun restorePreviewSheet_unlockedRealVault_showsProtectedConversationsAndFullCount() {
        val pending = buildPreviewWithProtectedConversation()

        composeRule.setContent {
            MySmsTheme {
                RestorePreviewBottomSheet(
                    pending = pending,
                    isRestoring = false,
                    onSelectionChange = {},
                    onConflictPolicyChange = {},
                    onConfirmRestore = {},
                    onDismiss = {},
                    isVaultUnlocked = true,
                    showProtectedVaultNotice = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("2 in backup").assertIsDisplayed()
        composeRule.onAllNodesWithTag("restore_preview_protected_vault_notice").assertCountEquals(0)

        composeRule.onNodeWithTag("restore_preview_conversations_btn").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Public Contact").assertIsDisplayed()
        composeRule.onNodeWithText("VaultMarkerContact").assertIsDisplayed()
    }

    private fun buildPreviewWithProtectedConversation(): PendingRestorePreview =
        PendingRestorePreview(
            archiveSource = RestoreArchiveSource.InMemoryBytes(ByteArray(0)),
            displayName = "vault-test.psmsbak",
            verifiedPayloadSha256 = "sha256",
            preview =
                RestoreArchivePreview(
                    smsCount = 1,
                    vaultAndTrashCount = 1,
                    protectedVaultCount = 1,
                    includesProtectedVault = true,
                    conversations =
                        listOf(
                            RestoreConversationSummary(
                                conversationKey = "+15550001111",
                                displayLabel = "Public Contact",
                                messageCount = 1,
                                earliestTimestampEpochMs = 1_765_000_001_000L,
                                latestTimestampEpochMs = 1_765_000_001_000L,
                                latestSnippet = "Public message",
                                isProtected = false,
                            ),
                            RestoreConversationSummary(
                                conversationKey = "+15550009999",
                                displayLabel = "VaultMarkerContact",
                                messageCount = 1,
                                earliestTimestampEpochMs = 1_765_000_002_000L,
                                latestTimestampEpochMs = 1_765_000_002_000L,
                                latestSnippet = "VAULT_SECRET_MARKER_123",
                                isProtected = true,
                            ),
                        ),
                    earliestTimestampEpochMs = 1_765_000_001_000L,
                    latestTimestampEpochMs = 1_765_000_002_000L,
                ),
            selection = RestoreContentSelection(includeSms = true),
        )
}
