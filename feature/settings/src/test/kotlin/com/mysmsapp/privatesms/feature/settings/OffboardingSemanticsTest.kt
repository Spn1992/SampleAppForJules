package com.mysmsapp.privatesms.feature.settings

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.HiddenThreadSummary
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class OffboardingSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun offboardingHiddenThreadRow_exposesSingleCheckboxToggleableNodePerUnlockedRow() {
        val trashThread =
            HiddenThreadSummary(
                threadId = 42L,
                storageState = MessageStorageState.TRASH_OWNED,
                displayTitle = "Old Promo Chat",
                addressSummary = "+919800000001",
                messageIds = listOf(1L, 2L, 3L),
                messageCount = 3,
                mmsAttachmentCount = 0,
                latestTimestampMillis = 1_764_500_000_000L,
                hasVaultOrigin = false,
            )
        val inventory =
            VaultTrashInventory(
                vaultConversationCount = 0,
                vaultMessageCount = 0,
                vaultMmsPhotoCount = 0,
                isVaultBiometricLocked = false,
                recycleBinMessageCount = 3,
                recycleBinMmsCount = 0,
                recycleBinLeadItemTitle = "Old Promo Chat",
                hiddenThreads = listOf(trashThread),
            )

        composeRule.setContent {
            MySmsTheme {
                DefaultSmsOffboardingScreen(
                    inventory = inventory,
                    onNavigateBack = {},
                    onSaveEncryptedBackupClick = {},
                    onRestoreSelectedAndLaunchSystemPicker = {},
                    isVaultUnlocked = true,
                )
            }
        }
        composeRule.waitForIdle()

        val row = composeRule.onNodeWithTag("offboarding_thread_row_TRASH_OWNED_42")
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
        row.assertIsOn()

        // Ensure there is only ONE ToggleableState node (no second focusable child Checkbox)
        val toggleableNodes =
            composeRule
                .onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
        assertEquals(
            "Unlocked offboarding row must expose exactly one Checkbox toggleable node",
            1,
            toggleableNodes.size,
        )

        row.performClick()
        composeRule.waitForIdle()
        row.assertIsOff()
    }

    @Test
    fun offboardingHiddenThreadRow_lockedVaultRowDoesNotDuplicateTitleOnDecorativeLockIcon() {
        val lockedVaultThread =
            HiddenThreadSummary(
                threadId = 99L,
                storageState = MessageStorageState.VAULT_OWNED,
                displayTitle = "Secret Chat",
                addressSummary = "+919800000099",
                messageIds = listOf(10L),
                messageCount = 1,
                mmsAttachmentCount = 0,
                latestTimestampMillis = 1_764_500_000_000L,
                hasVaultOrigin = true,
            )
        val inventory =
            VaultTrashInventory(
                vaultConversationCount = 1,
                vaultMessageCount = 1,
                vaultMmsPhotoCount = 0,
                isVaultBiometricLocked = true,
                recycleBinMessageCount = 0,
                recycleBinMmsCount = 0,
                recycleBinLeadItemTitle = null,
                hiddenThreads = listOf(lockedVaultThread),
            )

        composeRule.setContent {
            MySmsTheme {
                DefaultSmsOffboardingScreen(
                    inventory = inventory,
                    onNavigateBack = {},
                    onSaveEncryptedBackupClick = {},
                    onRestoreSelectedAndLaunchSystemPicker = {},
                    isVaultUnlocked = false,
                )
            }
        }
        composeRule.waitForIdle()

        val row = composeRule.onNodeWithTag("offboarding_thread_row_VAULT_OWNED_99")
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))

        // Unmerged tree must have zero nodes with ContentDescription matching the locked title
        // because the Lock icon is decorative (contentDescription = null) and Text provides the label.
        val duplicateIconNodes =
            composeRule
                .onAllNodes(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.ContentDescription,
                        listOf("Locked Private Vault conversation"),
                    ),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
        assertEquals(
            "Decorative Lock icon in locked offboarding row must have contentDescription = null",
            0,
            duplicateIconNodes.size,
        )
    }
}
