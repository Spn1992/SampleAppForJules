package com.mysmsapp.privatesms.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class VaultAndRecycleBinHeadingSemanticsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val sampleInventory =
        VaultTrashInventory(
            vaultConversationCount = 2,
            vaultMessageCount = 4,
            vaultMmsPhotoCount = 1,
            isVaultBiometricLocked = true,
            recycleBinMessageCount = 3,
            recycleBinMmsCount = 1,
            recycleBinLeadItemTitle = "Clinic Lab Report",
            hiddenThreads = emptyList(),
        )

    @Test
    fun vaultAndRecycleBinScreen_exposesHeadingSemanticsOnTopBarAndSectionHeaders() {
        composeRule.setContent {
            MySmsTheme {
                VaultAndRecycleBinScreen(
                    inventory = sampleInventory,
                    onNavigateBack = {},
                    onManageVaultClick = {},
                    onReviewRecycleBinClick = {},
                    onEmptyRecycleBinClick = {},
                    onRestoreOrBackupBeforeSwitchingClick = {},
                    onCheckDefaultSmsStatusClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        val activity = composeRule.activity
        composeRule
            .onNodeWithText(activity.getString(R.string.vault_bin_screen_title))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText(activity.getString(R.string.private_vault_title))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText(activity.getString(R.string.recycle_bin_title))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText(activity.getString(R.string.offboarding_card_title))
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun defaultSmsOffboardingScreen_exposesHeadingSemanticsOnTopBar() {
        composeRule.setContent {
            MySmsTheme {
                DefaultSmsOffboardingScreen(
                    inventory = sampleInventory,
                    onNavigateBack = {},
                    onSaveEncryptedBackupClick = {},
                    onRestoreSelectedAndLaunchSystemPicker = {},
                )
            }
        }
        composeRule.waitForIdle()

        val activity = composeRule.activity
        composeRule
            .onNodeWithText(activity.getString(R.string.offboarding_flow_title))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun privateVaultManagementScreenLocked_exposesHeadingSemanticsOnTopBarAndLockedTitle() {
        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = false,
                    vaultMessages = emptyList(),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                )
            }
        }
        composeRule.waitForIdle()

        val activity = composeRule.activity
        composeRule
            .onNodeWithText(activity.getString(R.string.private_vault_title))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText(activity.getString(R.string.vault_detail_locked_title))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun recycleBinReviewScreen_exposesHeadingSemanticsOnTopBar() {
        composeRule.setContent {
            MySmsTheme {
                RecycleBinReviewScreen(
                    trashedMessages = emptyList(),
                    nowMillis = 1_765_000_000_000L,
                    onNavigateBack = {},
                    onRestoreToInbox = {},
                    onRestoreToVault = {},
                    onEmptyBinClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        val activity = composeRule.activity
        composeRule
            .onNodeWithText(activity.getString(R.string.recycle_bin_title))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun recycleBinRetentionSheet_exposesHeadingSemanticsWhenOpened() {
        composeRule.setContent {
            MySmsTheme {
                VaultAndRecycleBinScreen(
                    inventory = sampleInventory,
                    onSelectRecycleBinRetention = {},
                    onNavigateBack = {},
                    onManageVaultClick = {},
                    onReviewRecycleBinClick = {},
                    onEmptyRecycleBinClick = {},
                    onRestoreOrBackupBeforeSwitchingClick = {},
                    onCheckDefaultSmsStatusClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recycle_bin_retention_trigger").performScrollTo().performClick()
        composeRule.waitForIdle()

        val activity = composeRule.activity
        composeRule.onNodeWithTag("recycle_bin_retention_sheet").assertIsDisplayed()
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag("recycle_bin_retention_sheet")) and
                    hasText(activity.getString(R.string.recycle_bin_retention_label)),
            ).assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun privateVaultSettingsSheet_exposesHeadingSemanticsWhenRealUnlocked() {
        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    vaultMessages = emptyList(),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("private_vault_settings_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        val activity = composeRule.activity
        composeRule.onNodeWithTag("private_vault_settings_sheet").assertIsDisplayed()
        composeRule
            .onNodeWithText(activity.getString(R.string.private_vault_settings_sheet_title))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText(activity.getString(R.string.vault_stealth_card_title))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }
}
