package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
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
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveRSettingsRegressionTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val componentActivityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun settingsScreen_usesPlainLanguageForDefaultSmsAndHumanizedInstallSource() {
        val uiState =
            SettingsUiState(
                isSmsRoleHeld = true,
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                leftSwipeAction = InboxSwipeAction.ARCHIVE,
            )

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = uiState,
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_ABOUT_SUPPORT)
        composeRule
            .onNodeWithText("RoleManager.ROLE_SMS", substring = true)
            .assertDoesNotExist()
        composeRule
            .onNodeWithText("STORE_MANAGED", substring = true)
            .assertDoesNotExist()
        composeRule.scrollToSettingsText("App store", substring = true)
        composeRule
            .onNodeWithText("App store", substring = true)
            .assertIsDisplayed()

        composeRule.navigateBackSettingsSubScreen()
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_APPEARANCE_INBOX)

        composeRule
            .scrollToSettingsTag(SettingsTestTags.SETTINGS_SWIPE_GESTURES_CARD)
            .assertIsDisplayed()

        composeRule
            .scrollToSettingsTag(SettingsTestTags.leftSwipeOption(InboxSwipeAction.ARCHIVE))
            .assertIsDisplayed()
            .assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
    }
}
