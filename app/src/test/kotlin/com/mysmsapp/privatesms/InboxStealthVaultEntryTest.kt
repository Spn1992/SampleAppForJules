package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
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

        composeRule.onNodeWithTag("inbox_open_vault_button").assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.TOP_BAR_TITLE).performTouchInput { longClick() }
        composeRule.waitForIdle()
        assertEquals(0, vaultOpenCount)

        composeRule.onNodeWithTag("inbox_open_vault_button").performClick()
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

        composeRule.onNodeWithTag("inbox_open_vault_button").assertDoesNotExist()
        composeRule.onNodeWithTag(InboxTestTags.TOP_BAR_TITLE).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.TOP_BAR_TITLE).performTouchInput { longClick() }
        composeRule.waitForIdle()
        assertEquals(1, vaultOpenCount)
    }
}
