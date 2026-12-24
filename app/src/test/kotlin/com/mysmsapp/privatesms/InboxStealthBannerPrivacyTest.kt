package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class InboxStealthBannerPrivacyTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description?) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val info =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun sampleHiddenInventory(): VaultTrashInventory =
        VaultTrashInventory(
            vaultConversationCount = 2,
            vaultMessageCount = 4,
            vaultMmsPhotoCount = 1,
            isVaultBiometricLocked = false,
            recycleBinMessageCount = 1,
            recycleBinMmsCount = 0,
            recycleBinLeadItemTitle = null,
            hiddenThreads = emptyList(),
        )

    @Test
    fun inboxHomeScreen_stealthEnabledAndDefaultSms_suppressesVaultBannerAndShortcuts() {
        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(0),
                    onOpenSettingsClick = {},
                    onOpenVaultAndRecycleBinClick = {},
                    hideVaultEntryPoints = true,
                    vaultTrashInventory = sampleHiddenInventory(),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.OPEN_VAULT_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(InboxTestTags.MORE_MENU_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.OPEN_VAULT_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag("role_banner_offboarding_guard").assertDoesNotExist()
        composeRule.onNodeWithTag("role_banner_open_offboarding_btn").assertDoesNotExist()
        composeRule.onNodeWithText("2 vault · 1 trash").assertDoesNotExist()
    }

    @Test
    fun inboxHomeScreen_stealthEnabledAndNotDefaultSms_showsLostDefaultBannerWithoutVaultCountsOrShortcut() {
        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = false,
                    sortingState = InboxSortingState.UpToDate(0),
                    onOpenSettingsClick = {},
                    onOpenVaultAndRecycleBinClick = {},
                    hideVaultEntryPoints = true,
                    vaultTrashInventory = sampleHiddenInventory(),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("lost_default_sms_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("role_banner_not_default").assertDoesNotExist()
        composeRule.onNodeWithTag("role_banner_offboarding_guard").assertDoesNotExist()
        composeRule.onNodeWithText("Restore hidden chats").assertDoesNotExist()
        composeRule.onNodeWithText("5 protected Vault and Trash messages", substring = true).assertDoesNotExist()
    }
}
