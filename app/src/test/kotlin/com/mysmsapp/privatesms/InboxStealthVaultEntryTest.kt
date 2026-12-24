package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.withKeyDown
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class InboxStealthVaultEntryTest {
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

    @Test
    fun inboxHomeScreen_whenStealthDisabled_showsVaultLockButtonAndTitleLongPressDoesNothing() {
        var vaultOpenCount = 0

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(0),
                    onOpenSettingsClick = {},
                    onOpenVaultAndRecycleBinClick = { vaultOpenCount += 1 },
                    hideVaultEntryPoints = false,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.OPEN_VAULT_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(InboxTestTags.TOP_BAR_TITLE).performTouchInput { longClick() }
        composeRule.waitForIdle()
        assertEquals(0, vaultOpenCount)

        composeRule.onNodeWithTag(InboxTestTags.MORE_MENU_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.OPEN_VAULT_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, vaultOpenCount)
    }

    @Test
    fun inboxHomeScreen_whenStealthEnabled_hidesVaultLockButtonAndLongPressingTitleOpensVault() {
        var vaultOpenCount = 0

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(0),
                    onOpenSettingsClick = {},
                    onOpenVaultAndRecycleBinClick = { vaultOpenCount += 1 },
                    hideVaultEntryPoints = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.OPEN_VAULT_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(InboxTestTags.MORE_MENU_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.OPEN_VAULT_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(InboxTestTags.TOP_BAR_TITLE).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.TOP_BAR_TITLE).performTouchInput { longClick() }
        composeRule.waitForIdle()
        assertEquals(1, vaultOpenCount)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun inboxHomeScreen_whenStealthEnabled_keyboardShortcutsOnTitleOpenVaultOnKeyUp() {
        var vaultOpenCount = 0

        composeRule.setContent {
            val inputModeManager = LocalInputModeManager.current
            LaunchedEffect(inputModeManager) {
                inputModeManager.requestInputMode(InputMode.Keyboard)
            }
            MySmsTheme {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(0),
                    onOpenSettingsClick = {},
                    onOpenVaultAndRecycleBinClick = { vaultOpenCount += 1 },
                    hideVaultEntryPoints = true,
                )
            }
        }
        composeRule.waitForIdle()

        val titleNode = composeRule.onNodeWithTag(InboxTestTags.TOP_BAR_TITLE).requestFocus()

        titleNode.performKeyInput {
            withKeyDown(Key.ShiftLeft) {
                pressKey(Key.Enter)
            }
        }
        composeRule.waitForIdle()
        assertEquals(1, vaultOpenCount)

        titleNode.performKeyInput {
            withKeyDown(Key.ShiftLeft) {
                pressKey(Key.NumPadEnter)
            }
        }
        composeRule.waitForIdle()
        assertEquals(2, vaultOpenCount)

        titleNode.performKeyInput {
            withKeyDown(Key.ShiftLeft) {
                pressKey(Key.Spacebar)
            }
        }
        composeRule.waitForIdle()
        assertEquals(3, vaultOpenCount)

        // Verify KeyDown alone does not open the vault; only KeyUp triggers it.
        titleNode.performKeyInput {
            keyDown(Key.Menu)
        }
        composeRule.waitForIdle()
        assertEquals(3, vaultOpenCount)

        titleNode.performKeyInput {
            keyUp(Key.Menu)
        }
        composeRule.waitForIdle()
        assertEquals(4, vaultOpenCount)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun inboxHomeScreen_whenStealthEnabled_plainEnterAndSpaceOnTitleDoNotOpenVault() {
        var vaultOpenCount = 0

        composeRule.setContent {
            val inputModeManager = LocalInputModeManager.current
            LaunchedEffect(inputModeManager) {
                inputModeManager.requestInputMode(InputMode.Keyboard)
            }
            MySmsTheme {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(0),
                    onOpenSettingsClick = {},
                    onOpenVaultAndRecycleBinClick = { vaultOpenCount += 1 },
                    hideVaultEntryPoints = true,
                )
            }
        }
        composeRule.waitForIdle()

        val titleNode = composeRule.onNodeWithTag(InboxTestTags.TOP_BAR_TITLE).requestFocus()
        titleNode.performKeyInput {
            pressKey(Key.Enter)
            pressKey(Key.NumPadEnter)
            pressKey(Key.Spacebar)
        }
        composeRule.waitForIdle()
        assertEquals(0, vaultOpenCount)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun inboxHomeScreen_whenStealthDisabled_keyboardTriggersOnTitleDoNotOpenVault() {
        var vaultOpenCount = 0

        composeRule.setContent {
            val inputModeManager = LocalInputModeManager.current
            LaunchedEffect(inputModeManager) {
                inputModeManager.requestInputMode(InputMode.Keyboard)
            }
            MySmsTheme {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(0),
                    onOpenSettingsClick = {},
                    onOpenVaultAndRecycleBinClick = { vaultOpenCount += 1 },
                    hideVaultEntryPoints = false,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.TOP_BAR_TITLE).performKeyInput {
            withKeyDown(Key.ShiftLeft) {
                pressKey(Key.Enter)
                pressKey(Key.NumPadEnter)
                pressKey(Key.Spacebar)
            }
            pressKey(Key.Menu)
        }
        composeRule.waitForIdle()
        assertEquals(0, vaultOpenCount)
    }
}
