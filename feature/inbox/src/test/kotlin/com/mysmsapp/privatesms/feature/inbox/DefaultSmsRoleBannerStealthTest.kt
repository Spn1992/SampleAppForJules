package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class DefaultSmsRoleBannerStealthTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleHiddenInventory(): VaultTrashInventory =
        VaultTrashInventory(
            vaultConversationCount = 2,
            vaultMessageCount = 5,
            vaultMmsPhotoCount = 1,
            isVaultBiometricLocked = false,
            recycleBinMessageCount = 1,
            recycleBinMmsCount = 0,
            recycleBinLeadItemTitle = null,
            hiddenThreads = emptyList(),
        )

    @Test
    fun defaultSmsRoleBanner_whenDefaultAndStealthEnabled_hidesOffboardingGuardAndCounts() {
        composeRule.setContent {
            MySmsTheme {
                DefaultSmsRoleBanner(
                    isDefaultSmsApp = true,
                    inventory = sampleHiddenInventory(),
                    onOpenGuidedOffboarding = {},
                    onRequestDefaultSmsRole = {},
                    hideVaultEntryPoints = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("role_banner_offboarding_guard").assertDoesNotExist()
        composeRule.onNodeWithTag("role_banner_open_offboarding_btn").assertDoesNotExist()
        composeRule.onNodeWithText("2 vault · 1 trash").assertDoesNotExist()
    }

    @Test
    fun defaultSmsRoleBanner_whenNotDefaultAndStealthEnabled_showsNeutralCopyWithoutVaultShortcut() {
        composeRule.setContent {
            MySmsTheme {
                DefaultSmsRoleBanner(
                    isDefaultSmsApp = false,
                    inventory = sampleHiddenInventory(),
                    onOpenGuidedOffboarding = {},
                    onRequestDefaultSmsRole = {},
                    hideVaultEntryPoints = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("role_banner_not_default").assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "Sending and receiving messages are paused until you set this app as your default messaging app.",
            ).assertIsDisplayed()
        composeRule.onNodeWithText("Restore hidden chats").assertDoesNotExist()
        composeRule.onNodeWithText("6 protected Vault and Trash messages", substring = true).assertDoesNotExist()
    }
}
