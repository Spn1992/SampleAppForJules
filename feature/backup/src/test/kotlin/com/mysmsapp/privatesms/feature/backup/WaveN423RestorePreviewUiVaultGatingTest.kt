package com.mysmsapp.privatesms.feature.backup

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationSummary
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsUiState
import com.mysmsapp.privatesms.feature.backup.ui.PendingRestorePreview
import com.mysmsapp.privatesms.feature.backup.ui.RESTORE_PREVIEW_AUTH_ERROR_BANNER_TAG
import com.mysmsapp.privatesms.feature.backup.ui.RESTORE_PREVIEW_AUTH_ERROR_DISMISS_BTN_TAG
import com.mysmsapp.privatesms.feature.backup.ui.RESTORE_PREVIEW_PROTECTED_VAULT_NOTICE_TAG
import com.mysmsapp.privatesms.feature.backup.ui.RESTORE_PREVIEW_UNLOCK_VAULT_BTN_TAG
import com.mysmsapp.privatesms.feature.backup.ui.RestoreArchiveSource
import com.mysmsapp.privatesms.feature.backup.ui.RestorePreviewBottomSheet
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
                    onRequestUnlockVault = {},
                    isVaultUnlocked = false,
                    showProtectedVaultNotice = false,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("1 in backup").assertIsDisplayed()
        composeRule.onAllNodesWithTag(RESTORE_PREVIEW_PROTECTED_VAULT_NOTICE_TAG).assertCountEquals(0)
        composeRule.onAllNodesWithTag(RESTORE_PREVIEW_UNLOCK_VAULT_BTN_TAG).assertCountEquals(0)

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
                    onRequestUnlockVault = {},
                    isVaultUnlocked = true,
                    showProtectedVaultNotice = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("2 in backup").assertIsDisplayed()
        composeRule.onAllNodesWithTag(RESTORE_PREVIEW_PROTECTED_VAULT_NOTICE_TAG).assertCountEquals(0)
        composeRule.onAllNodesWithTag(RESTORE_PREVIEW_UNLOCK_VAULT_BTN_TAG).assertCountEquals(0)

        composeRule.onNodeWithTag("restore_preview_conversations_btn").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Public Contact").assertIsDisplayed()
        composeRule.onNodeWithText("VaultMarkerContact").assertIsDisplayed()
    }

    @Test
    fun restorePreviewSheet_lockedMode_rendersInlineUnlockButtonWithAccessibilityAndRefreshesOnUnlock() {
        val pending = buildPreviewWithProtectedConversation()
        var isVaultUnlocked by mutableStateOf(false)
        var unlockRequested = false

        composeRule.setContent {
            MySmsTheme {
                RestorePreviewBottomSheet(
                    pending = pending,
                    isRestoring = false,
                    onSelectionChange = {},
                    onConflictPolicyChange = {},
                    onConfirmRestore = {},
                    onDismiss = {},
                    onRequestUnlockVault = {
                        unlockRequested = true
                        isVaultUnlocked = true
                    },
                    isVaultUnlocked = isVaultUnlocked,
                    showProtectedVaultNotice = true,
                )
            }
        }
        composeRule.waitForIdle()

        assertLockedVaultNoticeLiveRegionScoped()

        composeRule
            .onNode(
                hasTestTag(RESTORE_PREVIEW_UNLOCK_VAULT_BTN_TAG) and
                    hasAnyAncestor(hasTestTag(RESTORE_PREVIEW_PROTECTED_VAULT_NOTICE_TAG)),
            ).performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertTrue("Inline Unlock Vault button must invoke onRequestUnlockVault", unlockRequested)
        composeRule.onAllNodesWithTag(RESTORE_PREVIEW_PROTECTED_VAULT_NOTICE_TAG).assertCountEquals(0)
        composeRule.onAllNodesWithTag(RESTORE_PREVIEW_UNLOCK_VAULT_BTN_TAG).assertCountEquals(0)
        composeRule.onNodeWithText("2 in backup").assertIsDisplayed()

        composeRule.onNodeWithTag("restore_preview_conversations_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("VaultMarkerContact").assertIsDisplayed()
    }

    private fun assertLockedVaultNoticeLiveRegionScoped() {
        val bannerNode =
            composeRule
                .onNodeWithTag(RESTORE_PREVIEW_PROTECTED_VAULT_NOTICE_TAG)
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertNull(
            "Outer locked-vault banner must not carry LiveRegion when Unlock Vault action button is present",
            bannerNode.config.getOrNull(SemanticsProperties.LiveRegion),
        )
        assertNull(
            "Outer locked-vault banner must not absorb Unlock Vault button click semantics",
            bannerNode.config.getOrNull(SemanticsActions.OnClick),
        )
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag(RESTORE_PREVIEW_PROTECTED_VAULT_NOTICE_TAG)) and
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun restorePreviewSheet_whileRestoring_disablesInlineUnlockButton() {
        val pending = buildPreviewWithProtectedConversation()
        var unlockRequested = false

        composeRule.setContent {
            MySmsTheme {
                RestorePreviewBottomSheet(
                    pending = pending,
                    isRestoring = true,
                    onSelectionChange = {},
                    onConflictPolicyChange = {},
                    onConfirmRestore = {},
                    onDismiss = {},
                    onRequestUnlockVault = { unlockRequested = true },
                    isVaultUnlocked = false,
                    showProtectedVaultNotice = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RESTORE_PREVIEW_UNLOCK_VAULT_BTN_TAG)
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .performClick()
        composeRule.waitForIdle()

        assertFalse("Unlock Vault button must not fire while restoring", unlockRequested)
    }

    @Test
    fun restorePreviewSheet_nonPinVaultAuthError_rendersInsideSheetAndDismisses() {
        val pending = buildPreviewWithProtectedConversation()
        var authError by mutableStateOf<String?>("Biometric authentication failed. Please try again.")

        composeRule.setContent {
            MySmsTheme {
                RestorePreviewBottomSheet(
                    pending = pending,
                    isRestoring = false,
                    onSelectionChange = {},
                    onConflictPolicyChange = {},
                    onConfirmRestore = {},
                    onDismiss = {},
                    onRequestUnlockVault = {},
                    isVaultUnlocked = false,
                    showProtectedVaultNotice = true,
                    vaultAuthError = authError,
                    onDismissVaultAuthError = { authError = null },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RESTORE_PREVIEW_AUTH_ERROR_BANNER_TAG)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("Biometric authentication failed. Please try again.").assertIsDisplayed()

        composeRule
            .onNodeWithTag(RESTORE_PREVIEW_AUTH_ERROR_DISMISS_BTN_TAG)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertNull(authError)
        composeRule.onAllNodesWithTag(RESTORE_PREVIEW_AUTH_ERROR_BANNER_TAG).assertCountEquals(0)
    }

    @Test
    fun backupSettingsScreen_suspendRestorePreviewSheet_unmountsAndRemountsWithoutClearingState() {
        val pending = buildPreviewWithProtectedConversation()
        var suspendSheet by mutableStateOf(false)
        var unlockClicked = false

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = BackupSettingsUiState(pendingRestorePreview = pending),
                    canExportRealVault = false,
                    showVaultPlaintextExportOption = true,
                    onRequestRestorePreviewUnlockVault = { unlockClicked = true },
                    suspendRestorePreviewSheet = suspendSheet,
                    recoveryAuthError = "Vault authentication unavailable.",
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("restore_preview_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag(RESTORE_PREVIEW_AUTH_ERROR_BANNER_TAG).performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithTag("recovery_auth_error_banner").assertCountEquals(0)

        composeRule.onNodeWithTag(RESTORE_PREVIEW_UNLOCK_VAULT_BTN_TAG).performScrollTo().performClick()
        assertTrue(unlockClicked)

        suspendSheet = true
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("restore_preview_sheet").assertCountEquals(0)

        suspendSheet = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("restore_preview_sheet").assertIsDisplayed()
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
