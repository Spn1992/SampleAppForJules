package com.mysmsapp.privatesms.feature.applock

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveR3AppLockCopyAndA11yTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun appLockScreen_replacesEngineeringJargonWithPlainLanguageCopy() {
        composeRule.setContent {
            MySmsTheme {
                AppLockScreen(
                    isAppLockEnabled = true,
                    isPinConfigured = true,
                    feedbackMessage = null,
                    onBackClick = {},
                    onToggleAppLock = {},
                    onSetupPinClick = {},
                )
            }
        }

        composeRule.onNodeWithText("FLAG_SECURE", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("PBKDF2", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Keystore", substring = true).assertDoesNotExist()

        composeRule
            .onNodeWithText("App previews are hidden in recent apps.", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Vault PIN is set and securely protected on this device.")
            .performScrollTo()
            .assertIsDisplayed()
    }
}
