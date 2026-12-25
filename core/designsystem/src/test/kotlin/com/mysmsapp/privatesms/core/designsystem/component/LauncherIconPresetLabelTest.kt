package com.mysmsapp.privatesms.core.designsystem.component

import android.content.Context
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.LauncherIconPreset
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LauncherIconPresetLabelTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun resolveLauncherIconPresetLabel_formatsDefaultWithAppNameAndResolvesDisguises() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources

        assertEquals(
            "Default (${AppBrandConfig.DEFAULT_APP_NAME})",
            resolveLauncherIconPresetLabel(resources, LauncherIconPreset.DEFAULT),
        )
        assertEquals(
            "Default (AcmeSMS)",
            resolveLauncherIconPresetLabel(resources, LauncherIconPreset.DEFAULT, appName = "AcmeSMS"),
        )
        assertEquals(
            "Default (${AppBrandConfig.DEFAULT_APP_NAME})",
            resolveLauncherIconPresetLabel(resources, LauncherIconPreset.DEFAULT, appName = "   "),
        )
        assertEquals("Calculator", resolveLauncherIconPresetLabel(resources, LauncherIconPreset.CALCULATOR))
        assertEquals("Notes", resolveLauncherIconPresetLabel(resources, LauncherIconPreset.NOTES))
        assertEquals("Weather", resolveLauncherIconPresetLabel(resources, LauncherIconPreset.WEATHER))
    }

    @Test
    fun launcherIconPresetLabel_composableFormatsDynamicAppName() {
        composeRule.setContent {
            MySmsTheme {
                Text(
                    text = launcherIconPresetLabel(LauncherIconPreset.DEFAULT, appName = "VaultChat"),
                )
            }
        }

        composeRule.onNodeWithText("Default (VaultChat)").assertIsDisplayed()
    }
}
